package com.smartmeter.config;

import com.smartmeter.domain.*;
import com.smartmeter.repo.LandlordSettingsRepository;
import com.smartmeter.repo.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bootstraps the initial ADMIN account and (optionally) the first LANDLORD account
 * when none exist yet in the database and valid passwords are provided.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataInitializer implements CommandLineRunner {
    private final UserRepository users;
    private final LandlordSettingsRepository settings;
    private final PasswordEncoder encoder;

    @Value("${app.bootstrap.admin-username:admin@smartmeter.local}")
    private String adminUsername;

    @Value("${app.bootstrap.admin-password:}")
    private String adminPassword;

    @Value("${app.bootstrap.admin-name:System Admin}")
    private String adminFullName;

    @Value("${app.bootstrap.landlord-username}")
    private String username;

    @Value("${app.bootstrap.landlord-password}")
    private String password;

    @Value("${app.bootstrap.landlord-name}")
    private String fullName;

    @Override
    @Transactional
    public void run(String... args) {
        initAdminIfMissing();
        initFirstLandlordIfMissing();
    }

    private void initAdminIfMissing() {
        if (users.existsByRole(Role.ADMIN)) return;
        if (adminPassword == null || adminPassword.length() < 8) {
            log.warn("No admin exists. Set BOOT_ADMIN_PASS (min 8 chars) and restart to create the admin account.");
            return;
        }
        String normalizedUsername = adminUsername.trim().toLowerCase();
        if (users.existsByUsername(normalizedUsername)) {
            log.warn("Cannot bootstrap admin '{}': username already exists.", normalizedUsername);
            return;
        }
        AppUser admin = new AppUser();
        admin.setUsername(normalizedUsername);
        admin.setFullName(adminFullName.trim());
        admin.setRole(Role.ADMIN);
        admin.setActive(true);
        admin.setPasswordHash(encoder.encode(adminPassword));
        users.save(admin);
        log.info("Created initial admin '{}'", normalizedUsername);
    }

    private void initFirstLandlordIfMissing() {
        if (users.existsByRole(Role.LANDLORD)) return;
        if (password == null || password.length() < 8) {
            log.warn("No landlord exists. Set BOOT_LANDLORD_PASS (min 8 chars) and restart to create the first landlord.");
            return;
        }
        String normalizedUsername = username.trim().toLowerCase();
        if (users.existsByUsername(normalizedUsername)) {
            log.warn("Cannot bootstrap landlord '{}': username already exists.", normalizedUsername);
            return;
        }
        AppUser l = new AppUser();
        l.setUsername(normalizedUsername);
        l.setFullName(fullName.trim());
        l.setRole(Role.LANDLORD);
        l.setActive(true);
        l.setPasswordHash(encoder.encode(password));
        users.save(l);

        LandlordSettings s = new LandlordSettings();
        s.setLandlord(l);
        settings.save(s);
        log.info("Created first landlord '{}'", normalizedUsername);
    }
}
