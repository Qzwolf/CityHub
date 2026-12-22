package com.hmdp.agent.shop.agent;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;

import java.io.IOException;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/** Strict decoder for small model-produced argument and selection objects. */
final class ShopAgentJson {
    private static final ObjectReader READER = new ObjectMapper().readerFor(JsonNode.class)
            .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private ShopAgentJson() {
    }

    static JsonNode object(String source, String error, String... fields) {
        if (source == null || source.length() > 1024) throw new ShopAgentFailure(error);
        try {
            JsonNode node = READER.readValue(source);
            if (node == null || !node.isObject()) throw new ShopAgentFailure(error);
            List<String> allowed = Arrays.asList(fields);
            Iterator<String> names = node.fieldNames();
            while (names.hasNext()) {
                if (!allowed.contains(names.next())) throw new ShopAgentFailure(error);
            }
            return node;
        } catch (IOException ex) {
            throw new ShopAgentFailure(error);
        }
    }

    static long number(JsonNode value, long min, long max, String error) {
        if (!value.isIntegralNumber() || !value.canConvertToLong()
                || value.longValue() < min || value.longValue() > max) {
            throw new ShopAgentFailure(error);
        }
        return value.longValue();
    }
}
