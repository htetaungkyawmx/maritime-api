package com.mdt.maritime.ai;

import java.util.List;

/** Why the system believes a result. The challenge rejects predictions without one. */
public record Explanation(String summary, List<Factor> factors) {
    public record Factor(String name, String value) {
    }
}
