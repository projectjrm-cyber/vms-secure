package com.vms.repository;

import com.vms.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByUsername(String username);
    Boolean existsByUsername(String username);
    boolean existsByUsernameIgnoreCase(String username);
    Boolean existsByMobile(String mobile);
}