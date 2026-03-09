package com.pentlander.sasquach.rdparser;

import static com.pentlander.sasquach.rdparser.Scanner.TokenType.*;
import static java.lang.Character.isJavaIdentifierPart;
import static java.lang.Character.isJavaIdentifierStart;
import static java.util.Map.entry;

import com.pentlander.sasquach.Position;
import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.Range.Multi;
import com.pentlander.sasquach.Range.Single;
import com.pentlander.sasquach.Source;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

public class Scanner {
  private static final Map<String, TokenType> KEYWORDS = Map.ofEntries(
      entry("if", IF),
      entry("else", ELSE),
      entry("match", MATCH),
      entry("let", LET),
      entry("print", PRINT),
      entry("foreign", FOREIGN),
      entry("use", USE),
      entry("type", TYPE),
      entry("typealias", TYPEALIAS),
      entry("fn", FN),
      entry("struct", STRUCT),
      entry("loop", LOOP),
      entry("recur", RECUR),
      entry("true", TRUE),
      entry("false", FALSE)
  );

  private final Source source;
  private final List<Token> tokens = new ArrayList<>();
  private final List<Integer> newlineTokenIndexes = new ArrayList<>();
  /** Tracks brace depth for each nested string interpolation. */
  private final Deque<Integer> interpBraceDepth = new ArrayDeque<>();
  private int start = 0;
  private int startLine = 0;
  private int startLineIdx = 0;
  private int current = 0;
  private int currentLine = 0;
  private int currentLineIdx = 0;

  public Scanner(Source source) {
    this.source = source;
  }

  private String sourceStr() {
    return source.sourceString();
  }

  private boolean isAtEnd() {
    return current >= sourceStr().length();
  }

  private boolean isDigit(char c) {
    return c >= '0' && c <= '9';
  }

  private char advance() {
    return sourceStr().charAt(current++);
  }

  private void addToken(TokenType type) {
    addToken(type, null);
  }

  private void addToken(TokenType type, @Nullable String literal) {
    String text = currentSubstring();
    tokens.add(new Token(type, text, literal, currentRange()));
  }

  private boolean match(char expected) {
    if (isAtEnd()) return false;
    if (sourceStr().charAt(current) != expected) return false;

    current++;
    return true;
  }

  private TokenType match(char expected, TokenType matches, TokenType notMatches) {
    return match(expected) ? matches : notMatches;
  }

  private char peek() {
    return !isAtEnd() ? sourceStr().charAt(current) : '\0';
  }

  private char peekNext() {
    if (current + 1 >= sourceStr().length()) return '\0';
    return sourceStr().charAt(current + 1);
  }

  private void addChar() {
    while (peek() != '\'' && peek() != '\n' && !isAtEnd()) {
      advance();
    }

    if (isAtEnd() || peek() == '\n') {
      addToken(ERROR_TOKEN);
      return;
    }

    // The closing '
    advance();
    // Trim the surrounding single quotes.
    String value = sourceStr().substring(start + 1, current - 1);
    addToken(CHAR, value);
  }

  private void addString() {
    // start points at the opening '"', current is just past it
    int contentStart = current;

    while (peek() != '"' && peek() != '\n' && !isAtEnd()) {
      if (peek() == '$' && peekNext() == '{') {
        // Found interpolation: emit STRING_START or STRING_MID
        String value = sourceStr().substring(contentStart, current);
        var tokenType = tokens.isEmpty() || !tokens.getLast().hasType(STRING_END_INTERP)
            ? STRING_START : STRING_MID;
        addToken(tokenType, value);
        current += 2; // skip past "${"
        interpBraceDepth.push(0);
        return; // return to main scan loop to scan the interpolated expression
      }
      advance();
    }

    if (isAtEnd() || peek() == '\n') {
      addToken(ERROR_TOKEN);
      return;
    }

    // The closing "
    advance();

    // Check if this closes an interpolated string or is a plain string
    if (!tokens.isEmpty() && tokens.getLast().hasType(STRING_END_INTERP)) {
      // Final segment of an interpolated string
      String value = sourceStr().substring(contentStart, current - 1);
      addToken(STRING_END, value);
    } else {
      // Plain string with no interpolation
      String value = sourceStr().substring(start + 1, current - 1);
      addToken(STRING, value);
    }
  }

  private void addNumber() {
    while (isDigit(peek())) advance();

    // Look for a fractional part.
    if (peek() == '.' && isDigit(peekNext())) {
      // Consume the "."
      advance();

      while (isDigit(peek())) advance();
      addToken(DOUBLE_LIKE, currentSubstring());
    } else {
      addToken(INT_LIKE, currentSubstring());
    }
  }

  private String currentSubstring() {
    return sourceStr().substring(start, current);
  }

  private Range currentRange() {
    var startLineCol = start - startLineIdx;
    var startPos = new Position(startLine + 1, startLineCol);

    var currentLineCol = current - currentLineIdx;
    var currentPos = new Position(currentLine + 1, currentLineCol);

    return startPos.line() == currentPos.line()
        ? new Single(source.path(), startPos, currentPos.column() - startPos.column())
        : new Multi(source.path(), startPos, currentPos);
  }

  private void addIdentifier() {
    while (isJavaIdentifierPart(peek()) && !isAtEnd()) advance();

    var text = currentSubstring();
    var tokenType = KEYWORDS.getOrDefault(text,
        Character.isUpperCase(text.charAt(0)) ? TYPE_NAME : VALUE_NAME);
    addToken(tokenType);
  }

  private void scanToken() {
    char c = advance();
    switch (c) {
      case '(' -> addToken(L_PAREN);
      case ')' -> addToken(R_PAREN);
      case '{' -> {
        if (!interpBraceDepth.isEmpty()) {
          interpBraceDepth.push(interpBraceDepth.pop() + 1);
        }
        addToken(L_CURLY);
      }
      case '}' -> {
        if (!interpBraceDepth.isEmpty()) {
          int depth = interpBraceDepth.peek();
          if (depth == 0) {
            // This '}' closes the interpolation — emit STRING_END_INTERP and
            // resume scanning the rest of the string
            interpBraceDepth.pop();
            addToken(STRING_END_INTERP);
            // Reset start for the next string segment
            start = current;
            startLine = currentLine;
            startLineIdx = currentLineIdx;
            addString();
            return;
          } else {
            interpBraceDepth.pop();
            interpBraceDepth.push(depth - 1);
          }
        }
        addToken(R_CURLY);
      }
      case '[' -> addToken(L_BRACK);
      case ']' -> addToken(R_BRACK);
      case ',' -> addToken(COMMA);
      case ':' -> addToken(COLON);
      case '+' -> addToken(PLUS);
      case '*' -> addToken(STAR);
      case '#' -> addToken(POUND);
      case '-' -> addToken(match('>', ARROW, MINUS));
      case '.' -> addToken(match('.', DOT_DOT, DOT));
      case '!' -> addToken(match('=', BANG_EQ, BANG));
      case '=' -> addToken(match('=', EQ_EQ, EQ));
      case '<' -> addToken(match('=', LT_EQ, LT));
      case '>' -> addToken(match('=', GT_EQ, GT));
      case '/' -> {
        if (match('/')) {
          while (peek() != '\n' && !isAtEnd()) advance();
        } else {
          addToken(SLASH);
        }
      }
      case '|' -> {
        if (match('|')) {
          addToken(PIPE_PIPE);
        } else if (match('>')) {
          addToken(PIPE_OP);
        } else {
          addToken(PIPE);
        }
      }
      case '&' -> {
        if (match('&')) {
          addToken(AMP_AMP);
        } else {
          addToken(ERROR_TOKEN);
        }
      }
      case '\'' -> addChar();
      case '"' -> addString();
      case '\n' -> {
        newlineTokenIndexes.add(tokens.size());
        currentLine++;
        currentLineIdx = current;
      }
      case ' ', '\r', '\t' -> {}
      default -> {
        if (isDigit(c)) {
          addNumber();
        } else if (isJavaIdentifierStart(c)) {
          addIdentifier();
        } else {
          addToken(ERROR_TOKEN);
        }
      }
    }
  }

  Result scanTokens() {
    while (!isAtEnd()) {
      // We are at the beginning of the next lexeme.
      start = current;
      startLine = currentLine;
      startLineIdx = currentLineIdx;
      scanToken();
    }

    tokens.add(new Token(EOF, "", null, currentRange()));

    return new Result(tokens, Set.copyOf(newlineTokenIndexes));
  }

  record Result(List<Token> tokens,  Set<Integer> newlineIndexes) {}

  public record Token(TokenType type, String lexeme, @Nullable String literal, Range range) {
    public boolean hasType(TokenType tokenType) {
      return tokenType.equals(type);
    }

    public Range.Single singleRange() {
      return (Range.Single) range;
    }

    @Override
    public String toString() {
      var str = literal != null ? type + "[" + literal + "]" : "'" + lexeme + "'";
      return str + " @ " + range;
    }
  }

  public enum TokenType {
    PLUS, MINUS, STAR, SLASH, EQ, BANG, COMMA, DOT, POUND, PIPE, COLON,
    LT, GT, L_PAREN, R_PAREN, L_CURLY, R_CURLY, L_BRACK, R_BRACK,

    PIPE_OP, ARROW,
    LT_EQ, GT_EQ, EQ_EQ, BANG_EQ,
    AMP_AMP, PIPE_PIPE, DOT_DOT, SLASH_SLASH,

    IF, ELSE, MATCH, LET, PRINT, FOREIGN, USE, TYPE, TYPEALIAS, FN, STRUCT, LOOP, RECUR,
    TRUE, FALSE,

    TYPE_NAME, VALUE_NAME, CHAR, STRING, INT_LIKE, DOUBLE_LIKE,

    // String interpolation: "hello ${name}, age ${age} end"
    // Tokens: STRING_START("hello ") <expr> STRING_END_INTERP STRING_MID(", age ") <expr> STRING_END_INTERP STRING_END(" end")
    STRING_START,      // opening segment: "hello ${
    STRING_MID,        // middle segment:  }, age ${
    STRING_END_INTERP, // the } that closes an interpolated expression
    STRING_END,        // closing segment: } end"

    ERROR_TOKEN, EOF;

    @Override
    public String toString() {
      return switch (this) {
        case PLUS -> "+";
        case MINUS -> "-";
        case STAR -> "*";
        case SLASH -> "/";
        case EQ -> "=";
        case BANG -> "!";
        case COMMA -> ",";
        case DOT -> ".";
        case POUND -> "#";
        case PIPE -> "|";
        case COLON -> ":";
        case LT -> "<";
        case GT -> ">";
        case L_PAREN -> "(";
        case R_PAREN -> ")";
        case L_CURLY -> "{";
        case R_CURLY -> "}";
        case L_BRACK -> "[";
        case R_BRACK -> "]";
        case PIPE_OP -> "|>";
        case ARROW -> "->";
        case LT_EQ -> "<=";
        case GT_EQ -> ">=";
        case EQ_EQ -> "==";
        case BANG_EQ -> "!=";
        case AMP_AMP -> "&&";
        case PIPE_PIPE -> "||";
        case DOT_DOT -> "..";
        case SLASH_SLASH -> "//";
        case IF -> "if";
        case ELSE -> "else";
        case MATCH -> "match";
        case LET -> "let";
        case PRINT -> "print";
        case FOREIGN -> "foreign";
        case USE -> "use";
        case TYPE -> "type";
        case TYPEALIAS -> "typealias";
        case FN -> "fn";
        case STRUCT -> "struct";
        case LOOP -> "loop";
        case RECUR -> "recur";
        case TRUE -> "true";
        case FALSE -> "false";
        case TYPE_NAME -> "type name (starts with uppercase)";
        case VALUE_NAME -> "value name (starts with lowercase)";
        case CHAR -> "Char";
        case STRING -> "String";
        case STRING_START -> "string interpolation start";
        case STRING_MID -> "string interpolation middle";
        case STRING_END_INTERP -> "string interpolation end expression";
        case STRING_END -> "string interpolation end";
        case INT_LIKE -> "Int";
        case DOUBLE_LIKE -> "Double";
        case ERROR_TOKEN -> "Error";
        case EOF -> "EOF";
      };
    }
  }
}
