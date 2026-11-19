package com.libseat.dto.admin;

import com.libseat.entity.ChangeRequestStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class HandleChangeRequestRequest {

    /** APPROVED 或 REJECTED */
    @NotNull
    private ChangeRequestStatus action;

    @Size(max = 255)
    private String handleNote;
    @jakarta.validation.constraints.AssertTrue(message = "只允许批准或拒绝")
    public boolean isValidAction() { return action == ChangeRequestStatus.APPROVED || action == ChangeRequestStatus.REJECTED; }
}
