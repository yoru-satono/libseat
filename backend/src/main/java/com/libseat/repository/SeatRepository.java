package com.libseat.repository;

import com.libseat.entity.Seat;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.Optional;
import java.util.UUID;

public interface SeatRepository extends JpaRepository<Seat, UUID>, JpaSpecificationExecutor<Seat> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select e from Seat e where e.id = :id")
    java.util.Optional<Seat> lockById(@org.springframework.data.repository.query.Param("id") UUID id);


    Optional<Seat> findByQrToken(String qrToken);

    boolean existsByLibraryIdAndSeatNo(UUID libraryId, String seatNo);

    boolean existsByLibraryId(UUID libraryId);
}
