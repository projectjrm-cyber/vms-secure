package com.vms.repository;

import com.vms.entity.LoginAudit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface LoginAuditRepository
        extends JpaRepository<LoginAudit, Long> {

    LoginAudit findTopByUserIdOrderByLoginTimeDesc(Long userId);

}
