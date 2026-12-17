package dev.homelabinv.core.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.search.SearchQuery.Filter;
import dev.homelabinv.core.search.SearchQuery.Op;
import org.junit.jupiter.api.Test;

/** SPEC 16.3 unit test: the query parser. */
class QueryParserTest {
  @Test
  void filtersAndWords() {
    SearchQuery q = QueryParser.parse("status:spare cat:\"Hard drive\" r730 -tag:spare");
    assertThat(q.filters()).hasSize(3);
    assertThat(q.filters().get(0))
        .isEqualTo(new Filter("status", false, Op.EQ, java.util.List.of("spare"), 0));
    assertThat(q.filters().get(1).value()).isEqualTo("Hard drive");
    assertThat(q.filters().get(2).negated()).isTrue();
    assertThat(q.words()).containsExactly("r730");
  }

  @Test
  void listsAndOperators() {
    assertThat(QueryParser.parse("status:deployed,spare").filters().get(0).values())
        .containsExactly("deployed", "spare");
    Filter w = QueryParser.parse("warranty:<90d").filters().get(0);
    assertThat(w.op()).isEqualTo(Op.LT);
    assertThat(w.value()).isEqualTo("90d");
    Filter c = QueryParser.parse("custom.capacity_bytes:>=8TB").filters().get(0);
    assertThat(c.key()).isEqualTo("custom.capacity_bytes");
    assertThat(c.op()).isEqualTo(Op.GE);
    assertThat(QueryParser.parse("bought:>2024-06-01").filters().get(0).op()).isEqualTo(Op.GT);
    assertThat(QueryParser.parse("-has:location").filters().get(0).negated()).isTrue();
  }

  @Test
  void codeHistoryAndLabelFilters() {
    Filter h = QueryParser.parse("code-history:HL-000123").filters().get(0);
    assertThat(h.key()).isEqualTo("code-history");
    assertThat(h.value()).isEqualTo("HL-000123");
    Filter n = QueryParser.parse("-code-history:HL-1,HL-2").filters().get(0);
    assertThat(n.negated()).isTrue();
    assertThat(n.values()).containsExactly("HL-1", "HL-2");
    Filter l = QueryParser.parse("label:needed").filters().get(0);
    assertThat(l.key()).isEqualTo("label");
    assertThat(l.value()).isEqualTo("needed");
    assertThat(QueryParser.parse("label:none,outdated").filters().get(0).values())
        .containsExactly("none", "outdated");
  }

  @Test
  void macsAndQuotedPhrasesAreWords() {
    assertThat(QueryParser.parse("aa:bb:cc:dd:ee:ff").words()).containsExactly("aa:bb:cc:dd:ee:ff");
    assertThat(QueryParser.parse("\"r730 idrac\"").words()).containsExactly("r730 idrac");
    assertThat(QueryParser.parse("fe80::1").words()).containsExactly("fe80::1");
  }

  @Test
  void errorsNameTheTokenAndPosition() {
    assertThatThrownBy(() -> QueryParser.parse("status:spare bogus:1"))
        .isInstanceOf(QueryParseException.class)
        .hasFieldOrPropertyWithValue("position", 13)
        .hasMessageContaining("bogus");
    assertThatThrownBy(() -> QueryParser.parse("cat:\"Hard drive"))
        .hasMessageContaining("closing quote");
    assertThatThrownBy(() -> QueryParser.parse("status:")).hasMessageContaining("needs a value");
  }
}
