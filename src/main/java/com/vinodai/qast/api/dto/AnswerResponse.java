package com.vinodai.qast.api.dto;

import java.util.List;

public record AnswerResponse(String answer, double confidence, List<Citation> citations) {

}
