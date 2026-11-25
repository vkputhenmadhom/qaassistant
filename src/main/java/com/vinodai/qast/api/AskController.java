package com.vinodai.qast.api;

import com.vinodai.qast.api.dto.AnswerResponse;
import com.vinodai.qast.api.dto.AskRequest;
import com.vinodai.qast.rag.AskService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AskController {

    private final AskService askService;

    public AskController(AskService askService) {
        this.askService = askService;
    }

    @PostMapping("/ask")
    public AnswerResponse ask(@Valid @RequestBody AskRequest request) {
        return askService.ask(request.question());
    }
}
