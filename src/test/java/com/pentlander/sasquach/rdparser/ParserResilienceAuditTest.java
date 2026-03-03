package com.pentlander.sasquach.rdparser;

import static org.assertj.core.api.Assertions.assertThat;

import com.pentlander.sasquach.RangedError;
import com.pentlander.sasquach.Source;
import com.pentlander.sasquach.rdparser.Parser.ParseError;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Tests for parser crash sites and error message quality on malformed syntax.
 * These cover cases beyond basic delimiter issues — bad types, bad patterns,
 * missing sub-expressions, etc.
 */
class ParserResilienceAuditTest {

  private static List<RangedError> parseErrors(String sourceStr) {
    var source = Source.fromString("main", sourceStr);
    var scanner = new Scanner(source);
    var result = scanner.scanTokens();
    var parser = new Parser(result.tokens(), result.newlineIndexes());
    var sasqParser = new SasquachParser(parser);
    sasqParser.build();
    return parser.errors().errors();
  }

  private static String errorMessage(RangedError error) {
    return switch (error) {
      case ParseError pe -> pe.getMessage();
      default -> error.toPrettyString(Source.fromString("main", ""));
    };
  }

  private static void assertFirstErrorContains(String sourceStr, String substring) {
    var errors = parseErrors(sourceStr);
    assertThat(errors).as("Expected parse errors").isNotEmpty();
    assertThat(errorMessage(errors.getFirst()))
        .as("First error should mention '%s'", substring)
        .contains(substring);
  }

  // --- Bad type annotations (formerly crashed with IllegalStateException) ---

  @Test
  void badTypeAnnotation_numberInsteadOfType() {
    assertFirstErrorContains("Test { f = fn(x: 123) -> x }", "type");
  }

  @Test
  void badTypeAnnotation_lowercaseName() {
    assertFirstErrorContains("Test { f = fn(x: int) -> x }", "type");
  }

  // --- Struct type member missing colon (formerly crashed) ---

  @Test
  void structType_missingColon() {
    assertFirstErrorContains("Test { type Foo = { bar Int } }", ":");
  }

  // --- Match with invalid patterns ---

  @Test
  void match_invalidPattern() {
    var errors = parseErrors("""
        Test {
          f = match x {
            123 -> y,
          },
        }
        """);
    assertThat(errors).hasSize(1);
    assertThat(errorMessage(errors.getFirst())).contains("match pattern");
  }

  // --- If without proper subexpressions ---

  @Test
  void if_missingCondition() {
    assertFirstErrorContains("Test { f = if }", "expression");
  }

  @Test
  void if_missingBody() {
    assertFirstErrorContains("Test { f = if true }", "expression");
  }

  // --- Loop without parens ---

  @Test
  void loop_missingParens() {
    var errors = parseErrors("Test { f = loop x }");
    // Reports missing '(' and missing '->' — both are real errors, no cascade
    assertThat(errors).hasSize(2);
    assertThat(errorMessage(errors.getFirst())).contains("(");
    assertThat(errorMessage(errors.get(1))).contains("->");
  }

  // --- Empty struct type ---

  @Test
  void emptyStructType() {
    var errors = parseErrors("Test { type Foo = {} }");
    assertThat(errors).isEmpty();
  }

  // --- Missing expression in let ---

  @Test
  void let_missingExpression_nextLine() {
    // `let x =` followed by `10` on the next line — the parser correctly
    // treats 10 as the let expression (newline doesn't end a let binding)
    var errors = parseErrors("""
        Test {
          f = {
            let x =
            10
          },
        }
        """);
    assertThat(errors).isEmpty();
  }

  @Test
  void let_missingExpression_closingBrace() {
    // `let x = }` — the expression is truly missing
    assertFirstErrorContains("""
        Test {
          f = {
            let x =
          },
        }
        """, "expression");
  }

  // --- Stray delimiters in struct ---

  @Test
  void strayBracketInStruct() {
    assertFirstErrorContains("Test { ] }", "struct member");
  }

  // --- Garbage in function params ---

  @Test
  void garbageInFunctionParams() {
    assertFirstErrorContains("Test { f = fn(x $ y) -> x }", ",");
  }
}
