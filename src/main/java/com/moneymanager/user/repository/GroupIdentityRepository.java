package com.moneymanager.user.repository;

import com.moneymanager.user.entity.GroupIdentity;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GroupIdentityRepository extends JpaRepository<GroupIdentity, Long> {
    Optional<GroupIdentity> findByUsername(String username);
    Optional<GroupIdentity> findByUserCode(String userCode);
    Optional<GroupIdentity> findByGroupUserRef(String groupUserRef);
    List<GroupIdentity> findByUserIdIn(Collection<Long> userIds);
}
