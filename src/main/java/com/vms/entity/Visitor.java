package com.vms.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.vms.enums.VisitorStatus;
import jakarta.persistence.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "visitors")
public class Visitor {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String fullName;
    private String mobileNumber;
    private String purpose;
    private String contactPerson;

    private String idType;
    private String idNumber;

    @Column(name = "id_proof_last4", length = 4)
    private String idProofLast4;

    @Column(name = "police_station")
    private String policeStation;

    @Column(name = "previous_visit_count")
    private Integer previousVisitCount = 0;

    @Column(name = "current_visit_number")
    private Integer currentVisitNumber = 1;

    @Column(name = "total_visit_count")
    private Integer totalVisitCount = 1;

    @Column(name = "visit_date")
    private LocalDate visitDate;

    @Column(name = "officer_decision")
    private String officerDecision;

    // Retained for compatibility with existing records
    private String photoPath;
    private String idProofPath;

    @JsonIgnore
    private String photoKey;

    @JsonIgnore
    private String idProofKey;

    public String getPhotoKey() { return photoKey; }
    public void setPhotoKey(String photoKey) { this.photoKey = photoKey; }
    public String getIdProofKey() { return idProofKey; }
    public void setIdProofKey(String idProofKey) { this.idProofKey = idProofKey; }

    // PostgreSQL BYTEA storage
    @JsonIgnore
    @Column(name = "photo_data", columnDefinition = "bytea")
    private byte[] photoData;

    @JsonIgnore
    @Column(name = "id_proof_data", columnDefinition = "bytea")
    private byte[] idProofData;

    @Column(name = "photo_content_type", length = 100)
    private String photoContentType;

    @Column(name = "id_proof_content_type", length = 100)
    private String idProofContentType;

    @Column(name = "whatsapp_message_sid")
    private String whatsappMessageSid;

    @Column(name = "pa_whatsapp_message_sid")
    private String paWhatsappMessageSid;

    @Enumerated(EnumType.STRING)
    private VisitorStatus status;

    private LocalDateTime checkInTime;
    private LocalDateTime checkOutTime;

    @Column(name = "logged_by")
    private String loggedBy;

    @Column(name = "handled_by")
    private String handledBy;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getFullName() {
        return fullName;
    }

    public void setFullName(String fullName) {
        this.fullName = fullName;
    }

    public String getMobileNumber() {
        return mobileNumber;
    }

    public void setMobileNumber(String mobileNumber) {
        this.mobileNumber = mobileNumber;
    }

    public String getPurpose() {
        return purpose;
    }

    public void setPurpose(String purpose) {
        this.purpose = purpose;
    }

    public String getContactPerson() {
        return contactPerson;
    }

    public void setContactPerson(String contactPerson) {
        this.contactPerson = contactPerson;
    }

    public String getIdType() {
        return idType;
    }

    public void setIdType(String idType) {
        this.idType = idType;
    }

    public String getIdNumber() {
        return idNumber;
    }

    public void setIdNumber(String idNumber) {
        this.idNumber = idNumber;
    }

    public String getIdProofLast4() {
        return idProofLast4;
    }

    public void setIdProofLast4(String idProofLast4) {
        this.idProofLast4 = idProofLast4;
    }

    public String getPoliceStation() {
        return policeStation;
    }

    public void setPoliceStation(String policeStation) {
        this.policeStation = policeStation;
    }

    public Integer getPreviousVisitCount() {
        return previousVisitCount;
    }

    public void setPreviousVisitCount(Integer previousVisitCount) {
        this.previousVisitCount = previousVisitCount;
    }

    public Integer getCurrentVisitNumber() {
        return currentVisitNumber;
    }

    public void setCurrentVisitNumber(Integer currentVisitNumber) {
        this.currentVisitNumber = currentVisitNumber;
    }

    public Integer getTotalVisitCount() {
        return totalVisitCount;
    }

    public void setTotalVisitCount(Integer totalVisitCount) {
        this.totalVisitCount = totalVisitCount;
    }

    public LocalDate getVisitDate() {
        return visitDate;
    }

    public void setVisitDate(LocalDate visitDate) {
        this.visitDate = visitDate;
    }

    public String getOfficerDecision() {
        return officerDecision;
    }

    public void setOfficerDecision(String officerDecision) {
        this.officerDecision = officerDecision;
    }

    public String getPhotoPath() {
        return photoPath;
    }

    public void setPhotoPath(String photoPath) {
        this.photoPath = photoPath;
    }

    public String getIdProofPath() {
        return idProofPath;
    }

    public void setIdProofPath(String idProofPath) {
        this.idProofPath = idProofPath;
    }

    public byte[] getPhotoData() {
        return photoData;
    }

    public void setPhotoData(byte[] photoData) {
        this.photoData = photoData;
    }

    public boolean isIdProofAvailable() {
        return idProofData != null && idProofData.length > 0;
    }

    public byte[] getIdProofData() {
        return idProofData;
    }

    public void setIdProofData(byte[] idProofData) {
        this.idProofData = idProofData;
    }

    public String getPhotoContentType() {
        return photoContentType;
    }

    public void setPhotoContentType(String photoContentType) {
        this.photoContentType = photoContentType;
    }

    public String getIdProofContentType() {
        return idProofContentType;
    }

    public void setIdProofContentType(String idProofContentType) {
        this.idProofContentType = idProofContentType;
    }

    public String getWhatsappMessageSid() {
        return whatsappMessageSid;
    }

    public void setWhatsappMessageSid(String whatsappMessageSid) {
        this.whatsappMessageSid = whatsappMessageSid;
    }

    public String getPaWhatsappMessageSid() {
        return paWhatsappMessageSid;
    }

    public void setPaWhatsappMessageSid(String paWhatsappMessageSid) {
        this.paWhatsappMessageSid = paWhatsappMessageSid;
    }

    public VisitorStatus getStatus() {
        return status;
    }

    public void setStatus(VisitorStatus status) {
        this.status = status;
    }

    public LocalDateTime getCheckInTime() {
        return checkInTime;
    }

    public void setCheckInTime(LocalDateTime checkInTime) {
        this.checkInTime = checkInTime;
    }

    public LocalDateTime getCheckOutTime() {
        return checkOutTime;
    }

    public void setCheckOutTime(LocalDateTime checkOutTime) {
        this.checkOutTime = checkOutTime;
    }

    public String getLoggedBy() {
        return loggedBy;
    }

    public void setLoggedBy(String loggedBy) {
        this.loggedBy = loggedBy;
    }

    public String getHandledBy() {
        return handledBy;
    }

    public void setHandledBy(String handledBy) {
        this.handledBy = handledBy;
    }
}
