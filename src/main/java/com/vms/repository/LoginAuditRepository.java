package com.vms.repository;

import com.vms.entity.LoginAudit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface LoginAuditRepository
        extends JpaRepository<LoginAudit, Long> {

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select a from LoginAudit a where a.id = :id")
    java.util.Optional<LoginAudit> findForLogout(@org.springframework.data.repository.query.Param("id") Long id);

}
