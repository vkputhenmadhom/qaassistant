package com.vinodai.qast.guardrail;

import java.util.List;

public record GuardrailResponse(boolean intervened, boolean blocked, String outputText, List<String> reasons) {
}
