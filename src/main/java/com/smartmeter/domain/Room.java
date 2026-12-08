package com.smartmeter.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "rooms", uniqueConstraints = @UniqueConstraint(columnNames = {"landlord_id", "name"}))
@Getter @Setter @NoArgsConstructor
public class Room {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50)
    private String name;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "landlord_id")
    private AppUser landlord;

    @OneToOne(fetch = FetchType.LAZY, cascade = CascadeType.ALL, optional = false)
    @JoinColumn(name = "meter_id", unique = true)
    private Meter meter;

    @OneToMany(mappedBy = "room", fetch = FetchType.LAZY)
    private List<AppUser> tenants = new ArrayList<>();

    /** Vacates one specific tenant: disables their login and removes them from this room. */
    public void vacateTenant(AppUser tenant) {
        if (tenant != null) {
            tenant.setActive(false);
            tenant.setRoom(null);
            this.tenants.remove(tenant);
        }
    }

    /** True if at least one active tenant still occupies this room. */
    public boolean hasActiveTenants() {
        return this.tenants.stream()
                .anyMatch(t -> t.isActive() && t.getRoom() != null && this.id != null && this.id.equals(t.getRoom().getId()));
    }
}