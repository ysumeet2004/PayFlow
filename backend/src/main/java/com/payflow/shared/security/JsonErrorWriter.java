package com.payflow.shared.security;

import com.payflow.shared.api.ApiError;
import com.payflow.shared.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class JsonErrorWriter {

    private final JsonMapper mapper;

    public JsonErrorWriter(JsonMapper mapper) {
        this.mapper = mapper;
    }

    public void write(HttpServletResponse response, int status, String code, String reason, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ApiError body = new ApiError(false, message, code, reason, null, CorrelationIdFilter.current());
        mapper.writeValue(response.getOutputStream(), body);
    }
}
