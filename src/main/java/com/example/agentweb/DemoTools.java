package com.example.agentweb;

import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.ZonedDateTime;
import java.time.ZoneId;
import java.util.Map;

public class DemoTools {
    @Tool(name="calculate", readOnly=true, description="Calculate two decimal numbers. Operators: add, subtract, multiply, divide.")
    public Map<String, String> calculate(
            @ToolParam(name="left", description="Left decimal number") String left,
            @ToolParam(name="operator", description="add, subtract, multiply, divide") String operator,
            @ToolParam(name="right", description="Right decimal number") String right) {
        if (left.length() > 100 || right.length() > 100) throw new IllegalArgumentException("Number too long");
        var a = new BigDecimal(left); var b = new BigDecimal(right);
        var result = switch (operator) {
            case "add" -> a.add(b); case "subtract" -> a.subtract(b);
            case "multiply" -> a.multiply(b); case "divide" -> a.divide(b, MathContext.DECIMAL128);
            default -> throw new IllegalArgumentException("Unsupported operator");
        };
        return Map.of("result", result.stripTrailingZeros().toPlainString());
    }
    @Tool(name="current_time", readOnly=true, description="Get current time in an IANA timezone, such as Asia/Shanghai.")
    public Map<String, String> currentTime(@ToolParam(name="timezone", description="IANA timezone") String timezone) {
        return Map.of("time", ZonedDateTime.now(ZoneId.of(timezone)).toString());
    }
}
