package com.vinodai.qast.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record CourseLookupResult(Course course, String error) {
}
