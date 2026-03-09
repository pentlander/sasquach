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
    var result = scan("""
        Main {
          main = fn(): String -> {
            let cond = true
            "value: ${if cond { "yes" } else { "no" }}"
          }
        }
        """);
    var types = result.tokens().stream().map(Scanner.Token::type).toList();
    assertThat(types).contains(TokenType.STRING_START, TokenType.STRING_END_INTERP, TokenType.STRING_END);
    // Verify inner strings were scanned correctly
    var stringLiterals = result.tokens().stream()
        .filter(t -> t.type() == TokenType.STRING)
        .map(Scanner.Token::literal)
        .toList();
    assertThat(stringLiterals).contains("yes", "no");
  }
}
