//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
grammar LqlGrammar;

// ======================== Parser Rules ========================

query
    : queryExpr EOF
    ;

script
    : (SEMI | statement)* EOF
    ;

statement
    : PARAM (DOT fieldSegment)* EQ expr                                         # paramAssignStmt
    | unquotedIdent EQ queryExpr                                                # tableAssignStmt
    | fieldPath EQ expr                                                         # sysParamAssignStmt
    | queryExpr                                                                 # queryStmt
    ;

queryExpr
    : searchOp (PIPE pipeOp)*
    ;

searchOp
    : SEARCH streamRef (COMMA? streamRef)*
    ;

streamRef
    : QUOTED_IDENT
    | STRING
    ;

pipeOp
    : WHERE expr                                                                # wherePipeOp
    | TOP INTEGER BY (STAR | expr)                                              # topPipeOp
    | SORT BY sortItem (COMMA sortItem)*                                        # sortPipeOp
    | DEDUP expr (COMMA expr)*                                                  # dedupPipeOp
    | SELECT selectItem (COMMA selectItem)*                                     # selectPipeOp
    | EXTEND extendItem (COMMA extendItem)*                                     # extendPipeOp
    | COUNT                                                                     # countPipeOp
    | SUMMARIZE aggItem (COMMA aggItem)* (BY groupItem (COMMA groupItem)*)?     # summarizePipeOp
    | expr                                                                      # implicitWherePipeOp
    ;

sortItem
    : expr (ASC | DESC)?
    ;

selectItem
    : STAR                      # selectWildcardItem
    | expr (AS aliasName)?      # selectExprItem
    ;

extendItem
    : expr (AS aliasName)?
    ;

aggItem
    : unquotedIdent LPAREN (STAR | expr)? RPAREN (AS aliasName)?
    ;

groupItem
    : expr (AS aliasName)?
    ;

aliasName
    : QUOTED_IDENT
    | unquotedIdent
    ;

expr
    : primary                                                       # primaryExpr
    | op=(MINUS | PLUS) expr                                        # unarySignExpr
    | expr op=(STAR | SLASH) expr                                   # mulDivExpr
    | expr op=(PLUS | MINUS) expr                                   # addSubExpr
    | expr op=(EQ | NEQ | LT | LTE | GT | GTE) expr                 # comparisonExpr
    | NOT expr                                                      # notExpr
    | expr AND expr                                                 # andExpr
    | expr OR expr                                                  # orExpr
    ;

primary
    : STRING                                                        # stringLiteralExpr
    | INTEGER                                                       # integerLiteralExpr
    | FLOAT                                                         # floatLiteralExpr
    | INTERVAL                                                      # intervalLiteralExpr
    | (TRUE | FALSE)                                                # booleanLiteralExpr
    | NULL                                                          # nullLiteralExpr
    | LPAREN expr RPAREN                                            # parenExpr
    | LBRACKET (expr (COMMA expr)*)? RBRACKET                       # arrayLiteralExpr
    | PARAM (DOT fieldSegment)*                                     # paramRefExpr
    | unquotedIdent LPAREN (expr (COMMA expr)*)? RPAREN             # functionCallExpr
    | fieldPath                                                     # fieldRefExpr
    ;

fieldPath
    : fieldSegment (DOT fieldSegment)*
    ;

fieldSegment
    : QUOTED_IDENT
    | unquotedIdent
    ;

unquotedIdent
    : IDENT
    | SEARCH
    | WHERE
    | TOP
    | SORT
    | DEDUP
    | SELECT
    | EXTEND
    | COUNT
    | SUMMARIZE
    | BY
    | AS
    | ASC
    | DESC
    ;

// ======================== Lexer Rules ========================

// Case-insensitive keywords
SEARCH    : S E A R C H ;
WHERE     : W H E R E ;
TOP       : T O P ;
SORT      : S O R T ;
DEDUP     : D E D U P ;
SELECT    : S E L E C T ;
EXTEND    : E X T E N D ;
COUNT     : C O U N T ;
SUMMARIZE : S U M M A R I Z E ;
BY        : B Y ;
AS        : A S ;
ASC       : A S C ;
DESC      : D E S C ;
AND       : A N D ;
OR        : O R ;
NOT       : N O T ;
TRUE      : T R U E ;
FALSE     : F A L S E ;
NULL      : N U L L ;

// Literals and identifiers
STRING
    : '\'' ( '\\' . | '\'\'' | ~['\\] )* '\''
    ;

QUOTED_IDENT
    : '"' ( '""' | ~'"' )* '"'
    ;

PARAM
    : '$' [a-zA-Z_] [a-zA-Z_0-9]*
    ;

INTERVAL
    : [0-9]+ [dDhHmMsS]
    ;

FLOAT
    : [0-9]+ '.' [0-9]+ ([eE] [+-]? [0-9]+)?
    | [0-9]+ [eE] [+-]? [0-9]+
    ;

INTEGER
    : [0-9]+
    ;

IDENT
    : [a-zA-Z_] [a-zA-Z_0-9]*
    ;

// Operators and punctuation
PIPE     : '|' ;
SEMI     : ';' ;
COMMA    : ',' ;
DOT      : '.' ;
LPAREN   : '(' ;
RPAREN   : ')' ;
LBRACKET : '[' ;
RBRACKET : ']' ;
PLUS     : '+' ;
MINUS    : '-' ;
STAR     : '*' ;
SLASH    : '/' ;
NEQ      : '!=' ;
LTE      : '<=' ;
GTE      : '>=' ;
EQ       : '=' ;
LT       : '<' ;
GT       : '>' ;

// Comments and whitespace
LINE_COMMENT
    : '--' ~[\r\n]* -> skip
    ;

BLOCK_COMMENT
    : '/*' .*? '*/' -> skip
    ;

WS
    : [ \t\r\n]+ -> skip
    ;

// Case-insensitive letter fragments
fragment A : [aA] ;
fragment B : [bB] ;
fragment C : [cC] ;
fragment D : [dD] ;
fragment E : [eE] ;
fragment F : [fF] ;
fragment G : [gG] ;
fragment H : [hH] ;
fragment I : [iI] ;
fragment L : [lL] ;
fragment M : [mM] ;
fragment N : [nN] ;
fragment O : [oO] ;
fragment P : [pP] ;
fragment R : [rR] ;
fragment S : [sS] ;
fragment T : [tT] ;
fragment U : [uU] ;
fragment W : [wW] ;
fragment X : [xX] ;
fragment Y : [yY] ;
fragment Z : [zZ] ;
