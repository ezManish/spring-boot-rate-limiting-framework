package io.github.ezmanish.trafficcontrol.store.redis;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RedisKeyFormatterTest {

  @Test
  @DisplayName("TC-023: Rule key contains {clientHash} curly braces for Redis Cluster hash tagging")
  void testRuleKeyHashTag() {
    String key = RedisKeyFormatter.formatRuleKey("a1b2c3d4", "login", "per-minute");
    assertThat(key).isEqualTo("tc:{a1b2c3d4}:login:per-minute");
  }

  @Test
  @DisplayName(
      "TC-023: Concurrency key shares identical {clientHash} hash tag to prevent CROSSSLOT")
  void testConcurrencyKeyHashTag() {
    String key = RedisKeyFormatter.formatConcurrencyKey("a1b2c3d4", "login");
    assertThat(key).isEqualTo("tc:{a1b2c3d4}:login:conc");
  }

  @Test
  @DisplayName("Keys with curly braces are deterministically hashed so hash tags never break")
  void testBracesInClientKeySanitized() {
    String ruleKey = RedisKeyFormatter.formatRuleKey("}evil{user", "login", "r1");
    String concKey = RedisKeyFormatter.formatConcurrencyKey("}evil{user", "login");
    String tag1 = ruleKey.substring(ruleKey.indexOf('{') + 1, ruleKey.indexOf('}'));
    String tag2 = concKey.substring(concKey.indexOf('{') + 1, concKey.indexOf('}'));
    assertThat(tag1).isEqualTo(tag2).hasSize(16).doesNotContain("{").doesNotContain("}");
  }

  @Test
  @DisplayName("Empty client keys produce non-empty hash tags so Redis Cluster avoids CROSSSLOT")
  void testEmptyClientKeyHashesSafelyForClusterSlotAffinity() {
    String ruleKey = RedisKeyFormatter.formatRuleKey("", "login", "r1");
    String concKey = RedisKeyFormatter.formatConcurrencyKey("", "login");
    String tag1 = ruleKey.substring(ruleKey.indexOf('{') + 1, ruleKey.indexOf('}'));
    String tag2 = concKey.substring(concKey.indexOf('{') + 1, concKey.indexOf('}'));
    assertThat(tag1).isEqualTo(tag2).hasSize(16).isNotEmpty();
  }
}
