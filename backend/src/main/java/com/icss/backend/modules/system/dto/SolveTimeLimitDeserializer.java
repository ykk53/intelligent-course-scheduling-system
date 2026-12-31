package com.icss.backend.modules.system.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import java.io.IOException;

/** Keep this new setting strict without changing historical JSON coercion elsewhere. */
public class SolveTimeLimitDeserializer extends StdDeserializer<Integer> {
    public SolveTimeLimitDeserializer() { super(Integer.class); }

    @Override
    public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT))
            return context.reportInputMismatch(Integer.class, "最长求解时间必须为整数分钟");
        return parser.getIntValue();
    }
}
