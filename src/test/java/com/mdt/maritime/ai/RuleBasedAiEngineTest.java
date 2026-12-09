package com.mdt.maritime.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RuleBasedAiEngineTest {

    @Test
    void understandsEverydayWordsForWhatItCanFind() {
        assertThat(RuleBasedAiEngine.labelsFor("Orange life raft")).containsExactly("life_raft");
        assertThat(RuleBasedAiEngine.labelsFor("oil slick")).containsExactly("oil_spill");
        assertThat(RuleBasedAiEngine.labelsFor("Red container or capsized boat"))
                .containsExactlyInAnyOrder("container", "capsized_boat");
        assertThat(RuleBasedAiEngine.labelsFor("submarine")).isEmpty();
    }
}
