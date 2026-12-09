package com.vms.repository;

import com.vms.entity.Visitor;
import com.vms.enums.VisitorStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import java.util.List;
import java.util.Optional;

@Repository
public interface VisitorRepository extends JpaRepository<Visitor, Long> {

    /**
     * Find the exact visitor tied to a specific WhatsApp notification.
     */
    Optional<Visitor> findByPaWhatsappMessageSid(String sid);
    Optional<Visitor> findByWhatsappMessageSid(String whatsappMessageSid);

    @Query("SELECT v FROM Visitor v WHERE v.whatsappMessageSid = :sid OR v.paWhatsappMessageSid = :sid")
    Optional<Visitor> findByNotificationSid(@Param("sid") String sid);

    /**
     * Displays latest entries on the dashboard.
     */
    List<Visitor> findAllByOrderByCheckInTimeDesc();

    /**
     * Counts visitors by status for dashboard summaries.
     */
    long countByStatus(VisitorStatus status);

    /**
     * Counts visitors by officer decision (e.g. MEET_PA).
     */
    long countByOfficerDecision(String officerDecision);

    /**
     * Find all visitors by status.
     */
    List<Visitor> findByStatus(VisitorStatus status);

    /**
     * Find visitor history by mobile number.
     */
    List<Visitor> findByMobileNumber(String mobileNumber);

    /**
     * Ordered visit history for a returning visitor.
     */
    List<Visitor> findByMobileNumberOrderByCheckInTimeDesc(String mobileNumber);

    /**
     * Ordered visit history matching the last 10 digits (handles +91 vs 10-digit input).
     */
    @Query("SELECT v FROM Visitor v WHERE v.mobileNumber LIKE CONCAT('%', :last10) ORDER BY v.checkInTime DESC")
    List<Visitor> findByMobileEndingWith(@Param("last10") String last10);

    /**
     * Count total historical visits by mobile number.
     */
    long countByMobileNumber(String mobileNumber);

    /**
     * Count visits using a trimmed mobile number.
     */
    @Query("""
        SELECT COUNT(v)
        FROM Visitor v
        WHERE TRIM(v.mobileNumber) = :mobileNumber
        """)
    long countVisitsByMobileNumber(
            @Param("mobileNumber") String mobileNumber
    );

    /**
     * Find the most recent visitor by mobile number.
     */
    Optional<Visitor> findTopByMobileNumberOrderByCheckInTimeDesc(
            String mobileNumber
    );

    /**
     * Find all visitors for a specific officer and status.
     */
    @Query("""
        SELECT v
        FROM Visitor v
        WHERE v.contactPerson = :officerName
          AND v.status = :status
        ORDER BY v.id DESC
        """)
    List<Visitor> findByContactPersonAndStatus(
            @Param("officerName") String officerName,
            @Param("status") VisitorStatus status
    );

    /**
     * Find the latest pending visitor for an officer.
     */
    @Query("""
        SELECT v
        FROM Visitor v
        WHERE v.contactPerson = :officerName
          AND v.status = :status
        ORDER BY v.id DESC
        """)
    Optional<Visitor> findTopByContactPersonAndStatusOrderByIdDesc(
            @Param("officerName") String officerName,
            @Param("status") VisitorStatus status
    );

    /**
     * Find the latest visitor for an officer regardless of status.
     * Required for Officer Override logic.
     */
    Optional<Visitor> findTopByContactPersonOrderByIdDesc(
            String officerName
    );

    @Query(value = "SELECT * FROM visitors WHERE office_id = :office AND officer_tenure_id = :tenure ORDER BY id DESC", nativeQuery = true)
    List<Visitor> findCurrentOfficeVisits(@Param("office") Long office, @Param("tenure") Long tenure);

    @Query(value = "SELECT * FROM visitors WHERE id = :id AND office_id = :office AND officer_tenure_id = :tenure", nativeQuery = true)
    Optional<Visitor> findCurrentOfficeVisit(@Param("id") Long id, @Param("office") Long office, @Param("tenure") Long tenure);

    @Query(value = """
            SELECT * FROM visitors WHERE mobile_number = :mobile AND office_id = :office AND officer_tenure_id = :tenure
            ORDER BY check_in_time DESC, id DESC
            """, nativeQuery = true)
    List<Visitor> findCurrentOfficeHistory(@Param("mobile") String mobile, @Param("office") Long office, @Param("tenure") Long tenure);

    List<Visitor> findAllByOrderByIdDesc();

    boolean existsByContactPersonIgnoreCase(String contactPerson);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE Visitor v SET v.contactPerson = :newName WHERE v.contactPerson = :oldName")
    int renameOfficerOnVisits(@Param("oldName") String oldName, @Param("newName") String newName);

    @Transactional
    @Modifying
    @Query(value = """
        UPDATE visitors
        SET status = 'COMPLETED',
            check_out_time = CAST(check_in_time AS date) + TIME '18:00'
                + CASE WHEN CAST(check_in_time AS time) > TIME '18:00'
                       THEN INTERVAL '1 day' ELSE INTERVAL '0 days' END
        WHERE check_in_time <= :closingTime
          AND check_out_time IS NULL
          AND status IN ('PENDING', 'APPROVED')
        """, nativeQuery = true)
    int closeOpenVisitsThrough(@Param("closingTime") LocalDateTime closingTime);

    @Transactional
    @Modifying
    @Query(value = """
        UPDATE visitors v
        SET status = 'COMPLETED',
            check_out_time = CAST(v.check_in_time AS date) + TIME '18:00'
                + CASE WHEN CAST(v.check_in_time AS time) > TIME '18:00'
                       THEN INTERVAL '1 day' ELSE INTERVAL '0 days' END
        WHERE v.check_in_time <= :closingTime AND v.check_out_time IS NULL
          AND v.status IN ('PENDING', 'APPROVED')
          AND (EXISTS (
               SELECT 1 FROM officer_tenures t JOIN offices o ON o.id = t.office_id AND o.active
               WHERE t.id = v.officer_tenure_id AND t.ends_on IS NULL)
            OR EXISTS (
               SELECT 1 FROM visit_handovers h
               JOIN officer_tenures t ON t.id = h.successor_tenure_id AND t.ends_on IS NULL
               JOIN offices o ON o.id = t.office_id AND o.active
               WHERE h.visit_id = v.id AND h.closed_at IS NULL AND t.office_id = v.office_id))
        """, nativeQuery = true)
    int closeCentralizedOpenVisitsThrough(@Param("closingTime") LocalDateTime closingTime);
}
