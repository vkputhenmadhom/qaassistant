package com.vinodai.qast.observability;

import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

public record ModelPrice(@NotNull BigDecimal inputPerMillion, @NotNull BigDecimal outputPerMillion) {
}
