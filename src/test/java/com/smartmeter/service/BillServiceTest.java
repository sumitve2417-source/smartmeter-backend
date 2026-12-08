package com.smartmeter.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.smartmeter.repo.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
class BillServiceTest {

    @Mock private UserLookup lookup;
    @Mock private RoomRepository rooms;
    @Mock private WalletRepository wallets;
    @Mock private WalletTxnRepository walletTxns;
    @Mock private DailyConsumptionRepository dailyConsumption;
    @Mock private LandlordSettingsRepository landlordSettings;

    @InjectMocks
    private BillService billService;

    @Test
    void shouldReturnAvailablePeriodsList() {
        List<String> periods = billService.availablePeriods();
        assertNotNull(periods);
        assertEquals(12, periods.size(), "Should return exactly 12 months for the billing history dropdown");
    }
    @Test
    void shouldThrowExceptionWhenInvalidPeriodIsPassedToTenantBill() {
        // Arrange
        String username = "john_doe";
        String invalidPeriod = "2026/11"; // Wrong format

        // Mock the user lookup and room lookup so the code reaches the parse() step
        org.mockito.Mockito.when(lookup.byUsername(username))
                .thenReturn(new com.smartmeter.domain.AppUser());

        org.mockito.Mockito.when(rooms.findByTenantId(org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.Optional.of(new com.smartmeter.domain.Room()));

        // Act & Assert
        // When tenantBill runs with a bad period, your parse() method should trigger an exception
        assertThrows(RuntimeException.class, () -> {
            billService.tenantBill(username, invalidPeriod);
        }, "Should throw an exception for invalid period format");
    }

}