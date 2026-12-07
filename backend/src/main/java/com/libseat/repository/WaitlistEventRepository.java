package com.libseat.repository;

import com.libseat.entity.WaitlistEvent;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WaitlistEventRepository extends JpaRepository<WaitlistEvent,UUID> {}
