package com.vinodai.qast.eval;

import java.util.List;

public record EvalQuestion(String id, String question, String category, List<String> mustContain,
                           List<String> mustNotContain, boolean expectTool, String expectSource) {}
