package com.smartmeter.service;

import com.smartmeter.domain.*;
import com.smartmeter.mqtt.TelemetryPayload;
import com.smartmeter.repo.DailyConsumptionRepository;
import com.smartmeter.repo.LandlordSettingsRepository;
import com.smartmeter.repo.MeterRepository;
import com.smartmeter.repo.ReadingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * One telemetry sample in, one billing decision out. This is the core loop:
 *
 * delta kWh since last sample -> deduct room wallet -> cut relay if below minimum -> restore/alert as needed.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TelemetryService {
    private static final BigDecimal DEFAULT_TARIFF = new BigDecimal("8.00");
    private static final ZoneId INDIA_ZONE = ZoneId.of("Asia/Kolkata");
    // Year 2024 threshold in epoch millis (approx 1704067200000L) to catch un-synced ESP32 boot timestamps
    private static final long MIN_VALID_EPOCH = 1704067200000L;

    private final MeterRepository meters;
    private final ReadingRepository readings;
    private final DailyConsumptionRepository dailyConsumption;
    private final LandlordSettingsRepository landlordSettings;
    private final WalletService walletService;
    private final MeterCommandService meterCommands;
    private final SmsService smsService;

    @Transactional
    public void handle(TelemetryPayload p) {
        Meter meter = findAndValidateMeter(p.deviceId());
        if (meter == null) return;

        updateMeterTelemetry(meter, p);

        double delta = calculateValidDelta(p, meter);
        meter.setLastEnergyKwh(p.energyKwh());

        // GUARD CHECK: If the relay is already OFF, completely ignore billing and deductions
        if (!meter.isRelayOn()) {
            saveReading(meter, p, delta, BigDecimal.ZERO);
            return;
        }

        if (!isMeterReadyForBilling(meter)) {
            saveReading(meter, p, delta, BigDecimal.ZERO);
            return;
        }

        processBillingAndControlRelay(meter, p, delta);
    }

    // ---------- Clean Code: Extracted Single-Responsibility Helpers ----------

    private Meter findAndValidateMeter(String deviceId) {
        Meter meter = meters.findByDeviceIdWithRoomAndTenant(deviceId).orElse(null);
        if (meter == null) {
            log.warn("Telemetry from unknown device '{}' - ignored", deviceId);
        }
        return meter;
    }

    private void updateMeterTelemetry(Meter meter, TelemetryPayload p) {
        meter.setLastSeen(Instant.now());
        meter.setLastVoltage(p.voltage());
        meter.setLastCurrent(p.current());
        meter.setLastPowerW(p.powerW());
        meter.setLastFrequency(p.frequency());
        meter.setLastPowerFactor(p.powerFactor());
    }

    private double calculateValidDelta(TelemetryPayload p, Meter meter) {
        double delta = p.energyKwh() - meter.getLastEnergyKwh();
        return delta < 0 ? 0.0 : delta; // Guard against hardware counter reset
    }

    private boolean isMeterReadyForBilling(Meter meter) {
        Room room = meter.getRoom();
        return room != null && room.hasActiveTenants() && meter.getActivatedAt() != null;
    }

    private void processBillingAndControlRelay(Meter meter, TelemetryPayload p, double delta) {
        Room room = meter.getRoom();
        List<AppUser> activeTenants = room.getTenants().stream()
                .filter(AppUser::isActive)
                .toList();

        BigDecimal tariff = landlordSettings.findByLandlordId(room.getLandlord().getId())
                .map(LandlordSettings::getTariffPerKwh).orElse(DEFAULT_TARIFF);

        BigDecimal cost = tariff.multiply(BigDecimal.valueOf(delta)).setScale(2, RoundingMode.HALF_UP);
        saveReading(meter, p, delta, cost);

        if (cost.signum() <= 0) return;

        Instant resolvedInstant = resolveValidInstant(p.ts());
        upsertDailyConsumption(meter, resolvedInstant, delta, cost);

        Wallet wallet = walletService.apply(room.getId(), TxnType.USAGE, cost.negate(), "Usage " + trimKwh(delta) + " kWh");

        evaluateRelayAndAlerts(meter, activeTenants, wallet);
    }

    private void evaluateRelayAndAlerts(Meter meter, List<AppUser> activeTenants, Wallet wallet) {
        boolean shouldBeOn = wallet.getBalance().compareTo(wallet.getMinBalance()) > 0;
        BigDecimal warningThreshold = wallet.getMinBalance().multiply(new BigDecimal("1.2"));

        if (!shouldBeOn && meter.isRelayOn()) {
            meterCommands.sendRelay(meter, false);
            for (AppUser tenant : activeTenants) {
                smsService.sendLowBalanceCut(tenant, wallet.getBalance());
            }
        } else if (shouldBeOn && !meter.isRelayOn() && !meter.isManualLock()) {
            meterCommands.sendRelay(meter, true);
        } else if (shouldBeOn && wallet.getBalance().compareTo(warningThreshold) <= 0) {
            for (AppUser tenant : activeTenants) {
                smsService.sendLowBalanceWarning(tenant, wallet.getBalance());
            }
        }
    }

    /** Validates device epoch timestamp; falls back to current time if ESP32 hasn't synced NTP yet. */
    private Instant resolveValidInstant(long rawTs) {
        if (rawTs < MIN_VALID_EPOCH) {
            return Instant.now();
        }
        return Instant.ofEpochMilli(rawTs);
    }

    /** One row per meter per local calendar day, keeping the Month view correctly grouped by dates. */
    private void upsertDailyConsumption(Meter meter, Instant ts, double delta, BigDecimal cost) {
        LocalDate day = ts.atZone(INDIA_ZONE).toLocalDate();
        DailyConsumption row = dailyConsumption.findByMeterIdAndDay(meter.getId(), day).orElseGet(() -> {
            DailyConsumption d = new DailyConsumption();
            d.setMeter(meter);
            d.setDay(day);
            return d;
        });
        row.setKwh(row.getKwh() + delta);
        row.setRevenue(row.getRevenue().add(cost));
        dailyConsumption.save(row);
    }

    private void saveReading(Meter meter, TelemetryPayload p, double delta, BigDecimal cost) {
        Reading r = new Reading();
        r.setMeter(meter);
        r.setVoltage(p.voltage());
        r.setCurrent(p.current());
        r.setPowerW(p.powerW());
        r.setEnergyKwh(p.energyKwh());
        r.setFrequency(p.frequency());
        r.setPowerFactor(p.powerFactor());
        r.setDeltaKwh(delta);
        r.setCost(cost);

        Instant resolvedInstant = resolveValidInstant(p.ts());
        LocalDateTime localRecordedAt = LocalDateTime.ofInstant(resolvedInstant, INDIA_ZONE);
        r.setRecordedAt(localRecordedAt);

        readings.save(r);
    }

    private static String trimKwh(double d) {
        return BigDecimal.valueOf(d).setScale(4, RoundingMode.HALF_UP).toPlainString();
    }
}
