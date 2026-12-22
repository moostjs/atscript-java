package dev.atscript.query;

/** The tokens of the filter grammar, with the names its error messages use. */
enum TokenType {
  REGEX("regex"),
  STRING("string"),
  NUMBER("number"),
  BOOLEAN("boolean"),
  NULL("null"),
  NE("op-ne"),
  GTE("op-gte"),
  LTE("op-lte"),
  REGEX_OP("op-regex"),
  EQ("op-eq"),
  GT("op-gt"),
  LT("op-lt"),
  OR("or"),
  AND("and"),
  LPAREN("lparen"),
  RPAREN("rparen"),
  LBRACE("lbrace"),
  RBRACE("rbrace"),
  COMMA("comma"),
  BANG("bang"),
  KEYWORD("keyword"),
  WORD("word");

  final String text;

  TokenType(String text) {
    this.text = text;
  }
}
