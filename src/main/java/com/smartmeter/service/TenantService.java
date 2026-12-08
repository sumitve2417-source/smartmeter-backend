package com.smartmeter.service;

import com.smartmeter.domain.*;
import com.smartmeter.dto.Dto.*;
import com.smartmeter.repo.*;
import com.smartmeter.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

@Service
@RequiredArgsConstructor
public class TenantService {
    private final UserLookup lookup;
    private final WalletRepository wallets;
    private final WalletTxnRepository txns;
    private final LandlordSettingsRepository settingsRepo;
    private final RechargeRequestRepository recharges;

    @Transactional(readOnly = true)
    public TenantDashboard dashboard(String username) {
        AppUser tenant = lookup.byUsername(username);
        Room room = tenant.getRoom();
        Wallet wallet = findWalletForRoom(room);
        BigDecimal balance = (wallet != null && wallet.getBalance() != null) ? wallet.getBalance() : BigDecimal.ZERO;
        BigDecimal minBalance = (wallet != null && wallet.getMinBalance() != null) ? wallet.getMinBalance() : BigDecimal.ZERO;
        BigDecimal tariff = fetchTariff(tenant.getLandlord().getId());
        boolean isLowBalance = wallet != null && balance.compareTo(minBalance.multiply(new BigDecimal("1.2"))) <= 0;
        Meter meter = room == null ? null : room.getMeter();

        return new TenantDashboard(
                tenant.getFullName(),
                room == null ? null : room.getName(),
                balance,
                minBalance,
                tariff,
                meter == null || meter.isRelayOn(),
                isLowBalance,
                meter == null ? null : meter.getLastPowerW(),
                meter == null ? null : meter.getLastVoltage(),
                meter == null ? null : meter.getLastSeen()
        );
    }

    @Transactional(readOnly = true)
    public PaymentInfo paymentInfo(String username) {
        AppUser tenant = lookup.byUsername(username);
        LandlordSettings settings = settingsRepo.findByLandlordId(tenant.getLandlord().getId()).orElse(null);
        if (settings == null || settings.getRazorpayKeyId() == null) {
            throw ApiException.conflict("Your landlord has not configured Razorpay gateway keys yet");
        }
        return new PaymentInfo(settings.getRazorpayKeyId());
    }

    @Transactional
    public PaymentOrderResponse createPaymentOrder(String username, BigDecimal amount) {
        AppUser tenant = lookup.byUsername(username);
        Room room = tenant.getRoom();
        if (room == null) {
            throw ApiException.notFound("No room assigned");
        }

        LandlordSettings settings = settingsRepo.findByLandlordId(tenant.getLandlord().getId())
                .orElseThrow(() -> ApiException.conflict("Landlord settings not found"));

        if (settings.getRazorpayKeyId() == null || settings.getRazorpayKeySecret() == null) {
            throw ApiException.conflict("Landlord has not configured Razorpay keys yet");
        }

        try {
            com.razorpay.RazorpayClient razorpay = new com.razorpay.RazorpayClient(
                    settings.getRazorpayKeyId(), settings.getRazorpayKeySecret());

            int amountInPaise = amount.multiply(BigDecimal.valueOf(100)).intValueExact();
            org.json.JSONObject orderRequest = new org.json.JSONObject();
            orderRequest.put("amount", amountInPaise);
            orderRequest.put("currency", "INR");
            orderRequest.put("receipt", "room_" + room.getId() + "_" + System.currentTimeMillis());

            com.razorpay.Order order = razorpay.orders.create(orderRequest);
            String orderId = order.get("id");

            RechargeRequest req = new RechargeRequest();
            req.setTenant(tenant);
            req.setLandlord(tenant.getLandlord());
            req.setAmount(amount);
            req.setUtr(orderId);
            req.setStatus(RechargeStatus.PENDING);
            recharges.save(req);

            return new PaymentOrderResponse(orderId, amount, settings.getRazorpayKeyId(), room.getName());
        } catch (ArithmeticException e) {
            throw ApiException.bad("Invalid recharge amount precision");
        } catch (Exception e) {
            throw ApiException.bad("Could not initialize payment gateway order: " + e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public List<RechargeResponse> myRecharges(String username) {
        AppUser tenant = lookup.byUsername(username);
        return recharges.findTop20ByTenantIdOrderByCreatedAtDesc(tenant.getId())
                .stream()
                .map(r -> toDto(r, tenant))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<TxnResponse> transactions(String username) {
        AppUser tenant = lookup.byUsername(username);
        Wallet wallet = findWalletForRoom(tenant.getRoom());
        if (wallet == null) {
            throw ApiException.notFound("Wallet not found");
        }
        return txns.findTop50ByWalletIdOrderByCreatedAtDesc(wallet.getId())
                .stream()
                .map(x -> new TxnResponse(x.getType().name(), x.getAmount(), x.getBalanceAfter(), x.getReference(), x.getCreatedAt()))
                .toList();
    }

    // ---------- Single-Responsibility Clean Code Helpers ----------

    private Wallet findWalletForRoom(Room room) {
        if (room == null) return null;
        return wallets.findByRoomId(room.getId()).orElse(null);
    }

    private BigDecimal fetchTariff(Long landlordId) {
        return settingsRepo.findByLandlordId(landlordId)
                .map(LandlordSettings::getTariffPerKwh)
                .orElse(BigDecimal.ZERO);
    }

    private RechargeResponse toDto(RechargeRequest r, AppUser t) {
        Room room = r.getTenant().getRoom();
        String roomName = room == null ? "-" : room.getName();
        return new RechargeResponse(r.getId(), t.getFullName(), roomName, r.getAmount(), r.getUtr(),
                r.getStatus().name(), r.getCreatedAt());
    }
}
