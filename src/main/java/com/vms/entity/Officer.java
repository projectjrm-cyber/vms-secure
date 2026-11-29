package com.vms.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;

@Entity
@Data
@NoArgsConstructor // Replaces the manual default constructor
@AllArgsConstructor // Useful for creating objects quickly
@Table(name = "officers")
public class Officer {

    public static final String DEMO_MOBILE_NUMBER = "+910000000000";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(name = "pass_name", length = 120)
    private String passName;

    @Column(name = "employee_id", unique = true)
    private String employeeId;

    private String department;

    @Column(name = "mobile_number", nullable = false)
    private String mobileNumber;

    // --- NEW PA FIELDS ---

    @Column(name = "has_pa")
    private boolean hasPA = false; // Default to false

    @Column(name = "pa_name")
    private String paName;

    @Column(name = "pa_mobile_number")
    private String paMobileNumber;

    // --- MANUAL GETTERS/SETTERS (If not relying solely on Lombok) ---

    public boolean isHasPA() {
        return hasPA;
    }

    public void setHasPA(boolean hasPA) {
        this.hasPA = hasPA;
    }

    public String getPaName() {
        return paName;
    }

    public void setPaName(String paName) {
        this.paName = paName;
    }

    public String getPaMobileNumber() {
        return paMobileNumber;
    }

    public void setPaMobileNumber(String paMobileNumber) {
        this.paMobileNumber = paMobileNumber;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getEmployeeId() {
        return employeeId;
    }

    public void setEmployeeId(String employeeId) {
        this.employeeId = employeeId;
    }

    public String getDepartment() {
        return department;
    }

    public void setDepartment(String department) {
        this.department = department;
    }

    public String getMobileNumber() {
        return mobileNumber;
    }

    public void setMobileNumber(String mobileNumber) {
        this.mobileNumber = mobileNumber;
    }

}