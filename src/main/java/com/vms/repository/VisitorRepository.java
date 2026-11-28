package com.vms.repository;

import com.vms.entity.Visitor;
import com.vms.enums.VisitorStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface VisitorRepository extends JpaRepository<Visitor, Long> {

    /**
     * NO-ASSUMPTION MATCHING: Find the exact visitor tied to a specific WhatsApp notification.
     */
    Optional<Visitor> findByWhatsappMessageSid(String whatsappMessageSid);

    /**
     * Displays latest entries on your dashboard.
     */
    List<Visitor> findAllByOrderByCheckInTimeDesc();

    /**
     * Counts for the Dashboard Summary.
     */
    long countByStatus(VisitorStatus status);

    /**
     * Count by officerDecision (e.g., MEET_PA).
     */
    long countByOfficerDecision(String officerDecision);

    /**
     * Helper to find all visitors by a specific status.
     */
    List<Visitor> findByStatus(VisitorStatus status);

    /**
     * Helper to find visitor history by mobile number.
     */
    List<Visitor> findByMobileNumber(String mobileNumber);

    /**
     * Ordered visit history for a returning visitor by mobile number.
     */
    List<Visitor> findByMobileNumberOrderByCheckInTimeDesc(String mobileNumber);

    /**
     * Count total historical visits for a visitor by mobile number.
     */
    long countByMobileNumber(String mobileNumber);

    /**
     * Fallback historical count matching both normalized name and mobile number.
     */
    @Query("SELECT COUNT(v) FROM Visitor v WHERE TRIM(v.mobileNumber) = :mobileNumber")
    long countVisitsByMobileNumber(@Param("mobileNumber") String mobileNumber);

    /**
     * Find the most recent visitor by mobile number.
     */
    Optional<Visitor> findTopByMobileNumberOrderByCheckInTimeDesc(String mobileNumber);

    /**
     * Find all pending visitors for a specific officer.
     */
    @Query("SELECT v FROM Visitor v WHERE v.contactPerson = :officerName AND v.status = :status ORDER BY v.id DESC")
    List<Visitor> findByContactPersonAndStatus(@Param("officerName") String officerName, @Param("status") VisitorStatus status);

    /**
     * Find the single most recent pending visitor for an officer.
     */
    @Query("SELECT v FROM Visitor v WHERE v.contactPerson = :officerName AND v.status = :status ORDER BY v.id DESC")
    Optional<Visitor> findTopByContactPersonAndStatusOrderByIdDesc(@Param("officerName") String officerName, @Param("status") VisitorStatus status);

    /**
     * Find the most recent visitor for an officer regardless of status.
     * Required for Officer Override logic (e.g., Officer approving a visitor previously rejected by PA).
     */
    Optional<Visitor> findTopByContactPersonOrderByIdDesc(String officerName);
}
