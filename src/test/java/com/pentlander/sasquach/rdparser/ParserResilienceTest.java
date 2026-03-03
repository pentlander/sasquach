package com.pentlander.sasquach.rdparser;

import static org.assertj.core.api.Assertions.assertThat;

import com.pentlander.sasquach.RangedError;
import com.pentlander.sasquach.Source;
import com.pentlander.sasquach.rdparser.Parser.ParseError;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Tests for parser error recovery and error message quality.
 *
 * <p>Each test verifies:
 * <ul>
 *   <li>The parser does not crash (no exceptions)</li>
 *   <li>Errors are collected with readable messages</li>
 *   <li>Error messages point to the right location</li>
 *   <li>Where possible, multiple independent errors are reported</li>
 * </ul>
 */
class ParserResilienceTest {

  // ── Helpers ──────────────────────────────────────────────────────────

  /** Parse source and return errors without throwing. */
  private static List<RangedError> parseErrors(String sourceStr) {
    var source = Source.fromString("main", sourceStr);
    var scanner = new Scanner(source);
    var result = scanner.scanTokens();
    var parser = new Parser(result.tokens(), result.newlineIndexes());
    var sasqParser = new SasquachParser(parser);
    sasqParser.build();
    return parser.errors().errors();
  }

  private static void assertParsesOk(String sourceStr) {
    var errors = parseErrors(sourceStr);
    assertThat(errors).as("Expected no parse errors").isEmpty();
  }

  private static void assertHasErrors(String sourceStr, int expectedCount) {
    var errors = parseErrors(sourceStr);
    assertThat(errors)
        .as("Expected %d parse error(s) but got %d: %s", expectedCount, errors.size(), errors)
        .hasSize(expectedCount);
  }

  private static void assertHasErrorContaining(String sourceStr, String... messageSubstrings) {
    var errors = parseErrors(sourceStr);
    assertThat(errors).as("Expected parse errors but got none").isNotEmpty();
    for (String substring : messageSubstrings) {
      assertThat(errors)
          .as("Expected at least one error containing '%s'", substring)
          .anyMatch(e -> errorMessage(e).contains(substring));
    }
  }

  private static String errorMessage(RangedError error) {
    return switch (error) {
      case ParseError pe -> pe.getMessage();
      default -> error.toPrettyString(Source.fromString("main", ""));
    };
  }

  private static void assertHasAtLeastErrors(String sourceStr, int minCount) {
    var errors = parseErrors(sourceStr);
    assertThat(errors)
        .as("Expected at least %d error(s) but got %d: %s", minCount, errors.size(), errors)
        .hasSizeGreaterThanOrEqualTo(minCount);
  }

  private static void assertFirstErrorHasHint(String sourceStr, String hintSubstring) {
    var errors = parseErrors(sourceStr);
    assertThat(errors).isNotEmpty();
    var first = errors.getFirst();
    assertThat(first).isInstanceOf(ParseError.class);
    var hint = ((ParseError) first).hint();
    assertThat(hint)
        .as("Expected first error to have a hint containing '%s'", hintSubstring)
        .isNotNull()
        .contains(hintSubstring);
  }

  // ── Missing delimiters ──────────────────────────────────────────────

  @Nested
  class MissingDelimiters {

    @Test
    void missingCommaBetweenStructMembers_newline() {
      var errors = parseErrors("""
          Test {
            foo = 1
            bar = 2
          }
          """);
      // Should report error about missing comma but recover
      assertThat(errors).hasSize(1);
      assertThat(errorMessage(errors.getFirst())).contains(",");
    }

    @Test
    void missingCommaBetweenStructMembers_sameLine() {
      var errors = parseErrors("Test { foo = 1 bar = 2 }");
      assertThat(errors).hasSize(1);
      assertThat(errorMessage(errors.getFirst())).contains(",");
    }

    @Test
    void missingCommaBetweenStructMembers_hasHint() {
      assertFirstErrorHasHint("""
          Test {
            foo = 1
            bar = 2
          }
          """, "add ','");
    }

    @Test
    void missingClosingParen() {
      assertHasErrorContaining(
          "Test { foo = bar(1, 2 }",
          ")");
    }

    @Test
    void missingClosingCurly() {
      assertHasErrorContaining(
          "Test { foo = 1, bar = 2",
          "}");
    }

    @Test
    void missingClosingBracket() {
      assertHasErrorContaining(
          "Test { f = fn[A(x: A) -> x }",
          "]");
    }
  }

  // ── Extra/wrong delimiters ─────────────────────────────────────────

  @Nested
  class ExtraDelimiters {

    @Test
    void extraClosingParen() {
      var errors = parseErrors("Test { foo = bar()) }");
      assertThat(errors).isNotEmpty();
    }

    @Test
    void doubleComma() {
      var errors = parseErrors("Test { foo = 1,, bar = 2 }");
      assertThat(errors).isNotEmpty();
      // Should mention something about the unexpected second comma
    }

    @Test
    void wrongDelimiterForModule() {
      assertHasErrorContaining(
          "Test ( foo = 1 )",
          "{");
    }
  }

  // ── Missing tokens ─────────────────────────────────────────────────

  @Nested
  class MissingTokens {

    @Test
    void missingEqualsInMember() {
      assertHasErrorContaining(
          "Test { foo 1 }",
          "=");
    }

    @Test
    void missingArrowInFunction() {
      assertHasErrorContaining(
          "Test { f = fn(x) x }",
          "->");
    }

    @Test
    void missingExpressionAfterEquals() {
      var errors = parseErrors("Test { foo = }");
      assertThat(errors).isNotEmpty();
      // The error should indicate an expression was expected
    }
  }

  // ── Naming errors ──────────────────────────────────────────────────

  @Nested
  class NamingErrors {

    @Test
    void lowercaseModuleName() {
      assertHasErrorContaining(
          "test { foo = 1 }",
          "module name");
    }
  }

  // ── Trailing commas (should succeed) ───────────────────────────────

  @Nested
  class TrailingCommas {

    @Test
    void trailingCommaInStruct() {
      assertParsesOk("""
          Test {
            foo = 1,
            bar = 2,
          }
          """);
    }

    @Test
    void trailingCommaInFunctionArgs() {
      assertParsesOk("Test { foo = bar(1, 2,) }");
    }

    @Test
    void trailingCommaInTypeParams() {
      assertParsesOk("Test { f = fn[A,](x: A) -> x }");
    }
  }

  // ── Multiple errors ────────────────────────────────────────────────

  @Nested
  class MultipleErrors {

    @Test
    void multipleErrors_missingCommaAndUnclosedParen() {
      var errors = parseErrors("""
          Test {
            foo = 1
            bar = baz(
          }
          """);
      // Should report at least: missing comma + unclosed paren
      assertThat(errors)
          .as("Expected at least 2 errors but got %d: %s", errors.size(), errors)
          .hasSizeGreaterThanOrEqualTo(2);
    }
  }

  // ── Error message quality ─────────────────────────────────────────

  @Nested
  class ErrorMessageQuality {

    @Test
    void errorMessageDoesNotLeakTokenToString() {
      // Error messages should not contain the internal Token.toString() format like "@ 1:5-1:8"
      var errors = parseErrors("Test { foo 1 }");
      assertThat(errors).isNotEmpty();
      for (var error : errors) {
        assertThat(errorMessage(error))
            .as("Error message should not contain internal range format")
            .doesNotContain(" @ ");
      }
    }

    @Test
    void errorMessageShowsEofReadably() {
      var errors = parseErrors("Test { foo = 1");
      assertThat(errors).isNotEmpty();
      assertThat(errors).anyMatch(e -> errorMessage(e).contains("end of file"));
    }

    @Test
    void parseErrorHasPhaseLabel() {
      var errors = parseErrors("Test { foo 1 }");
      assertThat(errors).isNotEmpty();
      var first = errors.getFirst();
      assertThat(first).isInstanceOf(ParseError.class);
      assertThat(first.phase()).isEqualTo(com.pentlander.sasquach.Error.Phase.PARSE);
    }

    @Test
    void parseErrorHasKind() {
      var errors = parseErrors("Test { foo 1 }");
      assertThat(errors).isNotEmpty();
      var first = errors.getFirst();
      assertThat(first).isInstanceOf(ParseError.class);
      assertThat(((ParseError) first).kind()).isEqualTo(ParseError.Kind.EXPECTED_TOKEN);
    }
  }

  // ── Crash guards ──────────────────────────────────────────────────

  @Nested
  class CrashGuards {

    @Test
    void fnWithoutParens_doesNotCrash() {
      // fn -> x  (missing parameter list)
      var errors = parseErrors("Test { f = fn -> x }");
      assertThat(errors).isNotEmpty();
    }

    @Test
    void useWithoutName_doesNotCrash() {
      // use ,  (missing qualified name)
      var errors = parseErrors("Test { use , foo = 1 }");
      assertThat(errors).isNotEmpty();
    }

    @Test
    void emptySource_doesNotCrash() {
      assertParsesOk("");
    }

    @Test
    void onlyWhitespace_doesNotCrash() {
      assertParsesOk("  \n\n  ");
    }
  }
}
