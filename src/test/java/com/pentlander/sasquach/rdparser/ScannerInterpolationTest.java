package com.pentlander.sasquach.rdparser;

import static org.assertj.core.api.Assertions.assertThat;

import com.pentlander.sasquach.Source;
import com.pentlander.sasquach.rdparser.Scanner.TokenType;
import org.junit.jupiter.api.Test;

public class ScannerInterpolationTest {

  private Scanner.Result scan(String source) {
    return new Scanner(Source.fromString("test", source)).scanTokens();
  }

  @Test
  void simpleInterpolation() {
    var result = scan("""
        Main {
          main = fn(): String -> "hello ${name}"
        }
        """);
    var types = result.tokens().stream().map(Scanner.Token::type).toList();
    System.out.println("Tokens:");
    result.tokens().forEach(t -> System.out.println("  " + t));
    assertThat(types).contains(TokenType.STRING_START, TokenType.STRING_END_INTERP, TokenType.STRING_END);
  }

  @Test
  void innerStringInInterpolation() {
    // This represents: "value: ${if true { "yes" } else { "no" }}"
    // The inner "yes" and "no" are string literals inside the interpolated expression
    var sasqSource = "Main {\n  main = fn(): String -> \"value: ${if true { \"yes\" } else { \"no\" }}\"\n}\n";
    var result = scan(sasqSource);
    var types = result.tokens().stream().map(Scanner.Token::type).toList();
    var literals = result.tokens().stream()
        .filter(t -> t.type().toString().contains("string") || t.type() == TokenType.STRING
            || t.type() == TokenType.STRING_START || t.type() == TokenType.STRING_MID
            || t.type() == TokenType.STRING_END || t.type() == TokenType.STRING_END_INTERP)
        .toList();
    // Should have: STRING_START, ... STRING("yes"), ... STRING("no"), ... STRING_END_INTERP, STRING_END
    assertThat(types).contains(TokenType.STRING_START, TokenType.STRING_END_INTERP, TokenType.STRING_END);
    // Verify we got the inner strings too
    var stringTokens = result.tokens().stream()
        .filter(t -> t.type() == TokenType.STRING)
        .map(Scanner.Token::literal)
        .toList();
    assertThat(stringTokens).contains("yes", "no");
  }
}
