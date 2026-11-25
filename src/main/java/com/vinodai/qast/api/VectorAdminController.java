package com.vinodai.qast.api;

import com.vinodai.qast.api.dto.ResetResult;
import com.vinodai.qast.rag.VectorResetService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class VectorAdminController {

    private final VectorResetService vectorResetService;

    public VectorAdminController(VectorResetService vectorResetService) {
        this.vectorResetService = vectorResetService;
    }

    @GetMapping("/admin/csrf")
    public ResponseEntity<CsrfToken> csrf(CsrfToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(token);
    }

    @DeleteMapping("/admin/vectors")
    public ResetResult resetVectors() {
        return new ResetResult(vectorResetService.reset());
    }

}
