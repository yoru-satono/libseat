package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;

import com.libseat.common.Messages;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.UUID;

import com.libseat.dto.library.CreateLibraryRequest;
import com.libseat.dto.library.LibraryResponse;
import com.libseat.dto.library.UpdateLibraryRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class LibraryService {
    private final com.libseat.persistence.query.CatalogQueries reads;


    private final LibraryMapper libraryRepository;
    private final SeatMapper seatRepository;
    @org.springframework.beans.factory.annotation.Autowired private com.libseat.persistence.mapper.SystemRulesMapper rules;

    public List<LibraryResponse> listLibraries() {
        return reads.libraries();
    }

    public LibraryResponse getLibrary(UUID id) {
        return toResponse(findLibrary(id));
    }

    @Transactional
    public LibraryResponse createLibrary(CreateLibraryRequest req) {
        if (libraryRepository.existsByName(req.getName())) {
            throw new BusinessException(ErrorCode.LIBRARY_NAME_DUPLICATE);
        }
        LibraryRow lib = new LibraryRow();
        lib.setName(req.getName());
        lib.setAddress(req.getAddress());
        lib.setLogoUrl(req.getLogoUrl());
        libraryRepository.insert(lib);
        return toResponse(findLibrary(lib.getId()));
    }

    @Transactional
    public LibraryResponse updateLibrary(UUID id, UpdateLibraryRequest req) {
        if (req.getName() != null && req.getName().isBlank()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("libraryService.message"));
        }
        LibraryRow lib = findLibrary(id);
        if (req.getName() != null && !req.getName().equals(lib.getName())) {
            if (libraryRepository.existsByName(req.getName())) {
                throw new BusinessException(ErrorCode.LIBRARY_NAME_DUPLICATE);
            }
            lib.setName(req.getName());
        }
        if (req.getAddress() != null) lib.setAddress(req.getAddress());
        if (req.getLogoUrl() != null)  lib.setLogoUrl(req.getLogoUrl());
        if(req.getName()!=null || req.getAddress()!=null || req.getLogoUrl()!=null)
            libraryRepository.update(null,Wrappers.<LibraryRow>lambdaUpdate().eq(LibraryRow::getId,id).set(req.getName()!=null,LibraryRow::getName,lib.getName()).set(req.getAddress()!=null,LibraryRow::getAddress,lib.getAddress()).set(req.getLogoUrl()!=null,LibraryRow::getLogoUrl,lib.getLogoUrl()));
        return toResponse(lib);
    }

    @Transactional
    public void deleteLibrary(UUID id) {
        LibraryRow lib = findLibrary(id);
        if (seatRepository.existsByLibraryId(id)) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("libraryService.message2"));
        }
        if (rules.findByLibraryId(id).isPresent()) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("libraryService.message3"));
        libraryRepository.deleteById(lib.getId());
    }

    private LibraryRow findLibrary(UUID id) {
        return libraryRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("libraryService.message4")));
    }

    static LibraryResponse toResponse(LibraryRow lib) {
        return new LibraryResponse(
                lib.getId(), lib.getName(), lib.getAddress(), lib.getLogoUrl(), lib.getCreatedAt());
    }
}
