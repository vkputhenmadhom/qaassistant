package com.vinodai.qast.api;

import com.vinodai.qast.api.dto.AnswerResponse;
import com.vinodai.qast.api.dto.Citation;
import com.vinodai.qast.config.AdminSecurityConfig;
import com.vinodai.qast.rag.AskService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AskController.class,
        properties = {"QAST_ADMIN_USERNAME=test-admin", "QAST_ADMIN_PASSWORD=test-password"})
@Import(AdminSecurityConfig.class)
class AskControllerTests {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    AskService askService;

    @Test
    void delegatesValidQuestionsAndReturnsServiceResponse() throws Exception {
        when(askService.ask("What is Bedrock?")).thenReturn(new AnswerResponse("Answer", 0.8,
                List.of(new Citation("note.md", "quoted text", 0.9))));

        mvc.perform(post("/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"What is Bedrock?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("Answer"))
                .andExpect(jsonPath("$.confidence").value(0.8))
                .andExpect(jsonPath("$.citations[0].source").value("note.md"))
                .andExpect(jsonPath("$.citations[0].quote").value("quoted text"))
                .andExpect(jsonPath("$.citations[0].score").value(0.9));
        verify(askService).ask("What is Bedrock?");
    }

    @Test
    void invalidQuestionIsNotDelegated() throws Exception {
        mvc.perform(post("/ask").contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(askService);
    }
}
