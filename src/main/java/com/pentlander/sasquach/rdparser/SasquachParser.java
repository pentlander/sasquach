package com.pentlander.sasquach.rdparser;

import static com.pentlander.sasquach.rdparser.Scanner.TokenType.*;

import com.pentlander.sasquach.PackageName;
import com.pentlander.sasquach.Preconditions;
import com.pentlander.sasquach.RangedErrorList;
import com.pentlander.sasquach.Source;
import com.pentlander.sasquach.ast.CompilationUnit;
import com.pentlander.sasquach.rdparser.Parser.Mark;
import com.pentlander.sasquach.rdparser.Parser.MarkClosed;
import com.pentlander.sasquach.rdparser.Parser.MarkOpened;
import com.pentlander.sasquach.rdparser.Parser.ParseError;
import com.pentlander.sasquach.rdparser.Parser.Tree;
import com.pentlander.sasquach.rdparser.Parser.TreeKind;
import com.pentlander.sasquach.rdparser.Scanner.TokenType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

public class SasquachParser {
  private final Parser p;

  public SasquachParser(Parser parser) {
    this.p = parser;
  }

  public static CompileResult<@Nullable CompilationUnit> parse(Source source) {
    var scanner = new Scanner(source);
    var scanRes = scanner.scanTokens();
    var parser = new Parser(scanRes.tokens(), scanRes.newlineIndexes());
    var sasqParser = new SasquachParser(parser);
    var parseRes = sasqParser.build();
    if (parseRes.hasError()) {
      return CompileResult.of(null, parseRes.errors());
    }
    return AstBuilder.build(new PackageName(source.packageName()), source.path(),  parseRes.item());
  }

  CompileResult<@Nullable Tree> build() {
    compilationUnit();
    var errors = p.errors();
    if (!errors.isEmpty()) {
      return CompileResult.of(null, errors);
    }
    return CompileResult.of(p.buildTree(), RangedErrorList.empty());
  }

  void compilationUnit() {
    var mark = p.open();
    while (!p.isAtEnd()) {
      if (p.at(TYPE_NAME)) {
        module();
      } else if (!p.eat(EOF)) {
        p.advanceWithError("module name (must start with uppercase letter)");
      }
    }
    p.close(mark, TreeKind.COMP_UNIT);
  }

  private void module() {
    // Module identifier
    var mark = expectOpen(TYPE_NAME);
    if (p.at(L_CURLY)) {
      struct();
    } else if (!p.isAtEnd() && !p.at(EOF)) {
      p.addError(ParseError.Kind.EXPECTED_TOKEN, "'{'",
          "module body must be enclosed in '{' ... '}'");
    }

    p.close(mark, TreeKind.MODULE);
  }

  private MarkClosed struct() {
    var mark = expectOpen(L_CURLY);
    return struct(mark);
  }

  // Struct = '{' StructStatement (',' StructStatement)* ','? '}'
  private MarkClosed struct(MarkOpened mark) {
    while (!p.at(R_CURLY) && !p.isAtEnd()) {
      if (isStructStatementStart()) {
        structStatement();
        if (!p.at(R_CURLY)) {
          if (!p.eat(COMMA)) {
            // Auto-recover: next token starts a valid statement or closes struct
            if (isStructStatementStart() || p.at(R_CURLY)) {
              p.addError(ParseError.Kind.EXPECTED_TOKEN, "','",
                  "add ',' between struct members");
            } else {
              // Skip unexpected tokens until we can recover
              p.addError(ParseError.Kind.EXPECTED_TOKEN, "',' or '}'", null);
              while (!p.at(R_CURLY) && !p.at(COMMA) && !isStructStatementStart() && !p.isAtEnd()) {
                p.advance();
              }
              p.eat(COMMA); // consume recovery comma if found
            }
          }
        }
      } else {
        // Can't start a statement here — skip the token
        p.advanceWithError("struct member (use, type, value name, or '..')");
      }
    }
    p.expect(R_CURLY);
    return p.close(mark, TreeKind.EXPR_STRUCT);
  }

  private boolean isStructStatementStart() {
    return switch (p.peek()) {
      case USE, TYPE, TYPEALIAS, VALUE_NAME, DOT_DOT -> true;
      default -> false;
    };
  }

  // TypeParamList = '[' Identifier (',' Identifier)* ']'
  private void typeParamList() {
    var mark = expectOpen(L_BRACK);
    commaSeparated(R_BRACK, () -> p.eat(TYPE_NAME), () -> {});
    p.close(mark, TreeKind.TYPE_PARAM_LIST);
  }

  private void sumTypeDef() {
    var mark = assertOpen(PIPE);
    do {
      var variantMark = expectOpen(PIPE);
      p.expect(TYPE_NAME);
      if (p.at(L_CURLY)) {
        typeExpr();
        p.close(variantMark, TreeKind.VARIANT_TYPE_STRUCT);
      } else if (p.at(L_PAREN)) {
        typeExpr();
        p.close(variantMark, TreeKind.VARIANT_TYPE_TUPLE);
      } else {
        p.close(variantMark, TreeKind.VARIANT_TYPE_SINGLETON);
      }
    } while (p.at(PIPE) && !p.isAtEnd());
    p.close(mark, TreeKind.SUM_TYPEDEF);
  }

  // StructTypeMember = Name TypeAnnotation
  // StructTypeSpread = '..' NamedType?
  // StructType = '{' StructTypeMember | StructTypeSpread (',' StructTypeMember | StructTypeSpread)* '}'
  private void structType() {
    var mark = expectOpen(L_CURLY);
    boolean shouldContinue = true;
    while (!p.at(R_CURLY) && !p.isAtEnd() && shouldContinue) {
      switch (p.peek()) {
        case VALUE_NAME -> assertTree(VALUE_NAME, TreeKind.STRUCT_TYPE_MEMBER, this::typeAnnotation);
        case DOT_DOT -> assertTree(DOT_DOT, TreeKind.STRUCT_TYPE_SPREAD, () -> {
          if (p.at(TYPE_NAME)) namedType();
        });
        default -> shouldContinue = false;
      }
      if (!p.at(R_CURLY)) {
        p.expect(COMMA);
      }
    }
    p.expect(R_CURLY);
    p.close(mark, TreeKind.STRUCT_TYPE);
  }

  // TupleType = '(' TypeExpr ',' ( TypeExpr ',' )* ')'
  private void tupleType() {
    var mark = expectOpen(L_PAREN);
    commaSeparated(R_PAREN, this::isTypeExprStart, this::typeExpr);
    p.close(mark, TreeKind.TUPLE_TYPE);
  }

  // TypeArgList = '[' TypeExpr, (',' TypeExpr)* ']'
  private void typeArgList() {
    var mark = expectOpen(L_BRACK);
    commaSeparated(R_BRACK, this::isTypeExprStart, this::typeExpr);
    p.close(mark, TreeKind.TYPE_ARG_LIST);
  }

  // NamedType = Identifier ('.' Identifier)? TypeArgList?
  private void namedType() {
    var mark = expectOpen(TYPE_NAME);
    if (p.eat(DOT)) {
      p.expect(TYPE_NAME);
    }

    if (p.at(L_BRACK)) {
      typeArgList();
    }
    p.close(mark, TreeKind.NAMED_TYPE);
  }


  // FunctionParam = Identifier? Identifier TypeAnnotation? ('=' Expression)?
  private void functionParam() {
    // Either the label or the param name
    assertTree(VALUE_NAME, TreeKind.FUNCTION_PARAM, () -> {
      // If consume the next Identifier as well in case the first was a label
      p.eat(VALUE_NAME);
      if (p.at(COLON)) {
        typeAnnotation();
      }
      if (p.eat(EQ)) {
        expr();
      }
    });
  }

  // FunctionParamList = '(' FunctionParam? (',' FunctionParam)* ')'
  private void functionParamList() {
    if (!p.at(L_PAREN)) {
      p.addError(ParseError.Kind.EXPECTED_TOKEN, "'('",
          "function parameter list must start with '('");
      var mark = p.open();
      p.close(mark, TreeKind.FUNCTION_PARAM_LIST);
      return;
    }
    assertTree(
        L_PAREN,
        TreeKind.FUNCTION_PARAM_LIST,
        () -> commaSeparated(R_PAREN, () -> p.at(VALUE_NAME), this::functionParam));
  }

  // FunctionType = 'fn' TypeParamList? FunctionParamList '->' TypeExpr
  private void functionType() {
    var mark = p.open();
    p.expect(FN);
    if (p.at(L_BRACK)) {
      typeParamList();
    }
    functionParamList();
    p.expect(ARROW);
    typeExpr();
    p.close(mark, TreeKind.FUNCTION_TYPE);
  }

  // TypeAnnotation = ':' TypeExpr
  private void typeAnnotation() {
    if (!p.at(COLON)) {
      p.addError(ParseError.Kind.EXPECTED_TOKEN, "':'",
          "type annotations use ':' (e.g. 'name: Type')");
      var mark = p.open();
      p.close(mark, TreeKind.TYPE_ANNOTATION);
      return;
    }
    var mark = expectOpen(COLON);
    typeExpr();
    p.close(mark, TreeKind.TYPE_ANNOTATION);
  }

  private boolean isTypeExprStart() {
    return switch (p.peek()) {
      case L_CURLY, TYPE_NAME, L_PAREN, FN -> true;
      default -> false;
    };
  }

  // TypeExpr = StructType | NamedType | FunctionType | TupleType
  void typeExpr() {
    if (!isTypeExprStart()) {
      p.addError(ParseError.Kind.EXPECTED_TOKEN,
          "type (e.g. 'Int', 'String', '{...}', or 'fn(...) -> ...')", null);
      var mark = p.open();
      p.close(mark, TreeKind.ERROR_TREE);
      return;
    }

    var mark = p.open();
    switch (p.peek()) {
      // StructType
      case L_CURLY -> structType();
      // NamedType
      case TYPE_NAME -> namedType();
      // FunctionType
      case FN -> functionType();
      // TupleType
      case L_PAREN -> tupleType();
      default -> {} // unreachable due to isTypeExprStart check
    }
    p.close(mark, TreeKind.TYPE_EXPR);
  }

  void commaSeparated(TokenType endToken, Supplier<Boolean> checkShouldParse, Runnable parser, TokenType... recoveryTokens) {
    var recoverySet = Set.of(recoveryTokens);
    while (!p.at(endToken) && !p.isAtEnd()) {
      if (checkShouldParse.get()) {
        parser.run();
        if (!p.at(endToken)) {
          p.expect(COMMA);
        }
      } else {
        if (recoveryTokens.length == 0) {
          break;
        } else {
          if (recoverySet.contains(p.peek())) {
            break;
          }
          p.advanceWithError("expected");
        }
      }
    }
    p.expect(endToken);
  }

  private void qualifiedName() {
    if (!p.at(TYPE_NAME) && !p.at(VALUE_NAME)) {
      p.addError("qualified name (e.g. 'std/Option')");
      var mark = p.open();
      p.close(mark, TreeKind.QUALIFIED_NAME);
      return;
    }
    var mark = p.open();
    p.advance();
    do {
      p.expect(SLASH);
      p.expectName();
    } while (p.at(SLASH) && !p.isAtEnd());
    p.close(mark, TreeKind.QUALIFIED_NAME);
  }

  private void varDecl() {
    assertTree(LET, TreeKind.VAR_DECL, () -> {
      p.expect(VALUE_NAME);
      if (p.at(COLON)) {
        typeAnnotation();
      }
      p.expect(EQ);
      expr();
    });
  }

  private boolean isPatternStart() {
    return p.peek() == TYPE_NAME;
  }
  private void pattern() {
    checkStart(this::isPatternStart, "pattern");

    var mark = p.open();
    namedType();
    // Named tuple pattern
    if (p.eat(L_PAREN)) {
      commaSeparated(R_PAREN, () -> p.at(VALUE_NAME), p::advance);
    } else if (p.eat(L_CURLY)) {
      commaSeparated(R_CURLY, () -> p.at(VALUE_NAME), p::advance);
    }
    p.close(mark, TreeKind.PATTERN);
  }

  private void branch() {
    var mark = p.open();
    pattern();
    p.expect(ARROW);
    expr();
    p.close(mark, TreeKind.MATCH_BRANCH);
  }

  private void funcExpr() {
    p.expect(FN);
    if (p.at(L_BRACK)) {
      typeParamList();
    }
    functionParamList();
    if (p.eat(COLON)) {
      typeExpr();
    }
    p.expect(ARROW);
    expr();
  }


  public boolean isBlockStatementStart() {
    return switch (p.peek()) {
      case LET, PRINT -> true;
      default -> atExprStart();
    };
  }

  private void blockStatement() {
    var mark = p.open();
    switch (p.peek()) {
      case LET -> {
        p.advance();
        p.expect(VALUE_NAME);
        if (p.at(COLON)) {
          typeAnnotation();
        }
        p.expect(EQ);
        expr();
        p.close(mark, TreeKind.VAR_DECL);
      }
      case PRINT -> {
        p.advance();
        expr();
        p.close(mark, TreeKind.BLOCK_PRINT_STMT);
      }
      default -> {
        if (atExprStart()) {
          expr();
          p.close(mark, TreeKind.BLOCK_EXPR);
        } else {
          throw new IllegalStateException("Must check if valid start before calling");
        }
      }
    }
  }

  enum ExprState {
    UNARY, BINARY
  }

  enum Operator {
    UNKNOWN(-1),
    MEMBER_ACCESS(0), FOREIGN_ACCESS(0),
    APPLY(1),
    NOT(1), NEG(1),
    MULT(2), DIV(2),
    PLUS(3), MINUS(3),
    EQ(4), NEQ(4), GE(4), GT(4), LE(4), LT(4),
    AND(5), OR(5),
    PIPE(6),
    SEPARATOR(8),
    CLOSE_PAREN(9);

    private final int precedence;

    Operator(int precedence) {
      this.precedence = precedence;
    }

    public boolean higherPrecedenceThan(Operator other) {
      // Same precedence is treated as left-associative (<=), which makes
      // a |> b() |> c() parse as (a |> b()) |> c() and 1 + 2 + 3 as (1 + 2) + 3
      return precedence <= other.precedence;
    }

    public TreeKind toTreeKind() {
      return switch (this) {
        case MEMBER_ACCESS -> TreeKind.EXPR_MEMBER_ACCESS;
        case FOREIGN_ACCESS -> TreeKind.EXPR_FOREIGN_ACCESS;
        case NOT -> TreeKind.EXPR_NOT;
        case NEG -> TreeKind.EXPR_NEGATE;
        case MULT, DIV, PLUS, MINUS -> TreeKind.EXPR_BIN_MATH;
        case EQ, NEQ, GE, GT, LE, LT -> TreeKind.EXPR_BIN_COMPARE;
        case AND, OR -> TreeKind.EXPR_BIN_BOOLEAN;
        case APPLY -> TreeKind.EXPR_APPLY;
        case PIPE -> TreeKind.EXPR_PIPE;
        case UNKNOWN, SEPARATOR, CLOSE_PAREN -> throw new IllegalStateException();
      };
    }

    public static Operator fromToken(TokenType tokenType) {
      return switch (tokenType) {
        case PLUS -> Operator.PLUS;
        case MINUS -> Operator.MINUS;
        case STAR -> Operator.MULT;
        case SLASH -> Operator.DIV;
        case DOT -> Operator.MEMBER_ACCESS;
        case POUND -> Operator.FOREIGN_ACCESS;
        case EQ_EQ -> Operator.EQ;
        case BANG_EQ -> Operator.NEQ;
        case GT_EQ -> Operator.GE;
        case GT -> Operator.GT;
        case LT_EQ -> Operator.LE;
        case LT -> Operator.LT;
        case AMP_AMP -> Operator.AND;
        case PIPE_PIPE -> Operator.OR;
        case L_PAREN -> Operator.APPLY;
        case PIPE_OP -> Operator.PIPE;
        case COMMA -> Operator.SEPARATOR;
        case R_PAREN -> Operator.CLOSE_PAREN;
        default -> Operator.UNKNOWN;
      };
    }
  }

  private static final class OperatorState {
    private ExprState exprState = ExprState.UNARY;
    private final List<Operator> operatorStack = new ArrayList<>();
    private final List<Mark> operandStack = new ArrayList<>();
    private int openCount = 0;

    public ExprState exprState() {
      return exprState;
    }

    public void toggleState() {
      exprState = switch (exprState) {
        case UNARY -> ExprState.BINARY;
        case BINARY -> ExprState.UNARY;
      };
    }

    public void addOperator(Operator op) {
      if (op == Operator.APPLY) openCount++;

      operatorStack.add(op);
      toggleState();
    }

    public boolean operatorsEmpty() {
      return operatorStack.isEmpty();
    }


    public Operator peekOperator() {
      return operatorStack.getLast();
    }

    public Operator popOperator() {
      var op = operatorStack.removeLast();
      if (op == Operator.APPLY) openCount--;
      return op;
    }

    public void addOperand(Mark mark) {
      operandStack.add(mark);
    }

    public Mark popOperand() {
      return operandStack.removeLast();
    }

    public boolean isOpen() {
      return openCount > 0;
    }

    @Override
    public String toString() {
      return "OperatorState[" + "exprState=" + exprState + ", " + "operatorStack=" + operatorStack
          + ", " + "operandStack=" + operandStack + ']';
    }
  }

  void reduceOperator(OperatorState opState) {
    var operator = opState.popOperator();
    switch (operator) {
      case SEPARATOR -> opState.popOperand();
      case UNKNOWN, CLOSE_PAREN -> throw new IllegalStateException();
      default -> {
        opState.popOperand();
        var first = opState.popOperand();
        var mark = p.openBefore(first);
        p.close(mark, operator.toTreeKind());
        opState.addOperand(mark);
      }
    }
  }

  private boolean atExprStart() {
    return p.at(TYPE_NAME) || p.at(VALUE_NAME) || atExprDelimitedStart();
  }

  /**
   * Bounded lookahead to detect named struct construction.
   * Must be called when at TYPE_NAME. Checks for patterns like:
   * <ul>
   *   <li>{@code Foo { ... }}</li>
   *   <li>{@code Foo.T { ... }}</li>
   *   <li>{@code Foo[Int] { ... }}</li>
   *   <li>{@code Foo.T[Int] { ... }}</li>
   * </ul>
   */
  private boolean isNamedStructStart() {
    int offset = 1;

    // Skip optional DOT TYPE_NAME (qualified name like Foo.T)
    if (p.nth(offset) == DOT && p.nth(offset + 1) == TYPE_NAME) {
      offset += 2;
    }

    // Skip optional type args [...]
    if (p.nth(offset) == L_BRACK) {
      offset++;
      int depth = 1;
      while (depth > 0 && p.nth(offset) != EOF) {
        if (p.nth(offset) == L_BRACK) depth++;
        else if (p.nth(offset) == R_BRACK) depth--;
        offset++;
      }
    }

    // Must be followed by L_CURLY on the same line
    return p.nth(offset) == L_CURLY && !p.isNewlineBefore(offset);
  }

  private void expr() {
    var state = new OperatorState();
    while (true) {
      if (!exprState(state)) {
        break;
      }
    }
  }

  private boolean exprState(OperatorState opState) {
    boolean shouldContinue = true;
    switch (opState.exprState()) {
      case UNARY -> {
        if (atExprDelimitedStart()) {
          opState.addOperand(exprDelimited());
          opState.toggleState();
        } else if (p.at(TYPE_NAME)) {
          var mark = p.open();
          if (p.nth(1) == POUND) {
            // Foreign access: System#out
            p.advance();
            p.advance(); // POUND
            p.expect(VALUE_NAME);
            p.close(mark, TreeKind.EXPR_FOREIGN_ACCESS);
          } else if (isNamedStructStart()) {
            // Named struct: Foo { ... }, Foo.T { ... }, Foo[Int] { ... }
            namedType();
            struct();
            p.close(mark, TreeKind.EXPR_NAMED_STRUCT);
          } else {
            // Bare type reference: None, Option (let pratt handle DOT, APPLY)
            p.advance();
            p.close(mark, TreeKind.EXPR_VAR_REF);
          }
          opState.addOperand(mark);
          opState.toggleState();
        } else if (p.at(VALUE_NAME)) {
          // Always a var reference
          var mark = p.open();
          p.advance();
          p.close(mark, TreeKind.EXPR_VAR_REF);
          opState.addOperand(mark);
          opState.toggleState();
        } else if (p.at(R_PAREN) && opState.isOpen()) {
          // Reduce any pending operators (e.g. trailing comma SEPARATOR) to get back to APPLY
          while (!opState.operatorsEmpty() && opState.peekOperator() != Operator.APPLY) {
            reduceOperator(opState);
          }
          if (!opState.operatorsEmpty() && opState.peekOperator() == Operator.APPLY) {
            opState.popOperator();
            // Pop the function expr
            var mark = p.openBefore(opState.popOperand());
            p.advance();
            p.close(mark, TreeKind.EXPR_APPLY);
            opState.addOperand(mark);
            opState.toggleState();
          } else {
            p.advanceWithError("expression");
            shouldContinue = false;
          }
        } else {
          p.advanceWithError("expression");
          shouldContinue = false;
        }
      }
      // foo(1 + 3, bar)
      // Foo { bar = bar }
      case BINARY -> {
        // Type arguments on function calls: expr[Types](args)
        // Reduce pending operators first so TYPE_ARG_LIST ends up as a sibling
        // in EXPR_APPLY, not nested inside EXPR_MEMBER_ACCESS
        if (p.at(L_BRACK) && !p.startOfLine()) {
          while (!opState.operatorsEmpty() && opState.peekOperator() != Operator.APPLY) {
            reduceOperator(opState);
          }
          typeArgList();
          // Stay in BINARY — next token should be ( for function call
        }
        var op = Operator.fromToken(p.peek());
        // Only handle an APPLY with one or more args
        if (op == Operator.CLOSE_PAREN && opState.isOpen()) {
          while (opState.peekOperator() != Operator.APPLY) {
            reduceOperator(opState);
          }
          // Pop the first arg
          opState.popOperand();
          // Pop apply
          opState.popOperator();
          // Pop function name/expr
          var mark = p.openBefore(opState.popOperand());
          p.advance();
          p.close(mark, TreeKind.EXPR_APPLY);
          opState.addOperand(mark);
          // A separator (i.e. ',') is only valid when there's some sort of "open" operator in the stack, usually a '('. If a separator appears without an open operator, then it must be the end of a statement or an error
        } else if (op != Operator.UNKNOWN && op != Operator.CLOSE_PAREN) {
          while (!opState.operatorsEmpty() && opState.peekOperator() != Operator.APPLY
              && opState.peekOperator().higherPrecedenceThan(op)) {
            reduceOperator(opState);
          }
          if (op == Operator.APPLY && p.startOfLine() || (op == Operator.SEPARATOR && !opState.isOpen())) {
            shouldContinue = false;
          } else {
            opState.addOperator(op);
            p.advance();
          }
        } else {
          if (opState.isOpen()) {
            p.addError(ParseError.Kind.UNCLOSED_DELIMITER, "')'",
                "add ')' to close the function call");
          }
          while (!opState.operatorsEmpty()) {
            reduceOperator(opState);
          }
          shouldContinue = false;
        }
      }
    }
    return shouldContinue;
  }

  private boolean atExprDelimitedStart() {
    return switch (p.peek()) {
      case TRUE, FALSE, INT_LIKE, DOUBLE_LIKE, CHAR, STRING, STRING_START, FN, STRUCT, LOOP, RECUR, MATCH, L_PAREN, L_CURLY,
           MINUS, BANG, IF -> true;
      default -> false;
    };
  }

  private MarkClosed exprDelimited() {
    checkStart(this::atExprDelimitedStart, "expr");

    var mark = p.open();
    return switch (p.peek()) {
      case TRUE, FALSE, INT_LIKE, DOUBLE_LIKE, CHAR, STRING -> {
        p.advance();
        yield p.close(mark, TreeKind.EXPR_LITERAL);
      }
      case STRING_START -> {
        // "hello ${expr1}, age ${expr2} end"
        // Tokens: STRING_START("hello ") <expr> STRING_END_INTERP STRING_MID(", age ") <expr> STRING_END_INTERP STRING_END(" end")
        p.advance(); // consume STRING_START
        expr();      // parse the interpolated expression
        p.expect(STRING_END_INTERP);
        while (p.at(STRING_MID)) {
          p.advance(); // consume STRING_MID
          expr();      // parse the next interpolated expression
          p.expect(STRING_END_INTERP);
        }
        p.expect(STRING_END);
        yield p.close(mark, TreeKind.EXPR_STRING_TEMPLATE);
      }
      case LOOP -> {
        p.advance();
        if (p.eat(L_PAREN)) {
          var varDeclsMark = p.open();
          commaSeparated(R_PAREN, () -> p.at(LET), this::varDecl);
          p.close(varDeclsMark, TreeKind.LOOP_VAR_DECLS);
        } else {
          p.addError("'('");
          // Emit empty var decls so the tree shape is consistent
          var varDeclsMark = p.open();
          p.close(varDeclsMark, TreeKind.LOOP_VAR_DECLS);
        }
        p.expect(ARROW);
        expr();
        yield p.close(mark, TreeKind.EXPR_LOOP);
      }
      case RECUR -> {
        p.advance();
        if (!p.eat(L_PAREN)) {
          p.addError("'('");
        } else {
          commaSeparated(R_PAREN, this::atExprStart, this::expr);
        }
        yield p.close(mark, TreeKind.EXPR_RECUR);
      }
      case IF -> {
        p.advance();
        expr();
        expr();
        if (p.eat(ELSE)) {
          expr();
        }
        yield p.close(mark, TreeKind.EXPR_IF);
      }
      case MATCH -> {
        p.advance();
        expr();
        p.expect(L_CURLY);
        if (!p.at(R_CURLY) && !isPatternStart()) {
          p.addError(ParseError.Kind.EXPECTED_TOKEN,
              "match pattern (type name like 'Some', 'None', etc.)", null);
          // Skip tokens until we find a pattern start, comma, or closing brace
          while (!p.at(R_CURLY) && !isPatternStart() && !p.isAtEnd()) {
            p.advance();
          }
        }
        commaSeparated(R_CURLY, this::isPatternStart, this::branch);
        yield p.close(mark, TreeKind.EXPR_MATCH);
      }
      case FN -> {
        funcExpr();
        yield p.close(mark, TreeKind.EXPR_FUNC);
      }
      // UnitExpr | ParenExpr | TupleExpr
      case L_PAREN -> {
        p.advance();
        if (p.eat(R_PAREN)) {
          // () — unit value (zero-element tuple)
          yield p.close(mark, TreeKind.EXPR_TUPLE);
        }
        expr();
        if (p.eat(COMMA)) {
          commaSeparated(R_PAREN, this::atExprStart, this::expr);
          yield p.close(mark, TreeKind.EXPR_TUPLE);
        } else if (p.eat(R_PAREN)) {
          yield p.close(mark, TreeKind.EXPR_PAREN);
        } else {
          p.addError(ParseError.Kind.UNCLOSED_DELIMITER, "')'",
              "add ')' to close the parenthesized expression");
          yield p.close(mark, TreeKind.EXPR_PAREN);
        }
      }
      case STRUCT -> {
        p.advance();
        p.expect(L_CURLY);
        yield struct(mark);
      }
      case L_CURLY -> {
        p.advance();
        while (!p.at(R_CURLY) && !p.isAtEnd()) {
          if (isBlockStatementStart()) {
            blockStatement();
          } else {
            break;
          }
        }
        p.expect(R_CURLY);
        yield p.close(mark, TreeKind.EXPR_BLOCK);
      }
      case MINUS -> {
        p.advance();
        expr();
        yield p.close(mark, TreeKind.EXPR_NEGATE);
      }
      case BANG -> {
        p.advance();
        expr();
        yield p.close(mark, TreeKind.EXPR_NOT);
      }
      default -> p.advanceWithError(mark, "expression");
    };
  }

  private void structStatement() {
    var mark = p.open();
    switch (p.peek()) {
      case USE -> {
        p.advance();
        p.eat(FOREIGN);
        qualifiedName();
      }
      case TYPE, TYPEALIAS -> {
        p.advance();
        p.expect(TYPE_NAME);
        if (p.at(L_BRACK)) {
          typeParamList();
        }
        p.expect(EQ);

        switch (p.peek()) {
          case PIPE -> sumTypeDef();
          default -> typeExpr();
        }
      }
      // Member definition
      case VALUE_NAME -> {
        p.advance();
        p.expect(EQ);
        expr();
      }
      // Spread operator
      case DOT_DOT -> {
        p.advance();
        expr();
      }
      default -> {
        if (!p.isAtEnd()) {
          p.advanceWithError("struct member");
        }
      }
    }
    p.close(mark, TreeKind.STRUCT_STATEMENT);
  }

  private MarkOpened assertOpen(TokenType tokenType) {
    assertAt(tokenType);
    return p.open();
  }

  private MarkOpened expectOpen(TokenType tokenType) {
    var mark = assertOpen(tokenType);
    p.expect(tokenType);
    return mark;
  }

  private void assertTree(TokenType tokenType, TreeKind treeKind, Runnable runnable) {
    assertAt(tokenType);
    var mark = p.open();
    p.expect(tokenType);
    runnable.run();
    p.close(mark, treeKind);
  }

  private void assertAt(TokenType... tokenTypes) {
    for (var type : tokenTypes) {
      if (p.at(type)) return;
    }
    throwIllegalState("Expected to be at token type '%s', found: %s".formatted(
        Arrays.toString(
            tokenTypes), p.peekToken()));
  }

  private void throwIllegalState(String msg) {
    throw new IllegalStateException(msg);
  }

  // Check that the method used to check if the starting token is valid matches the actual implementation
  private void checkStart(Supplier<Boolean> startPred, String checkName) {
    Preconditions.checkState(startPred.get(), "Does not match " + checkName + " start");
  }

}
