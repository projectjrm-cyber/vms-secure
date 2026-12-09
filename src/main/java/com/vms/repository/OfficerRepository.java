package com.vms.repository;

import com.vms.entity.Officer;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface OfficerRepository extends JpaRepository<Officer, Long> {
    // Critical: This allows the WhatsApp service to find the phone number by name
    Officer findByName(String name);
    boolean existsByName(String name);
    boolean existsByNameIgnoreCaseAndMobileNumber(String name, String mobileNumber);
    boolean existsByEmployeeIdAndIdNot(String employeeId, Long id);

    Optional<Officer> findByMobileNumber(String mobileNumber);
}