package io.github.oftx.aedix.core.script;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.terrain.TerrainSampler;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Clean-room, zero-dependency sandboxed procedural building script engine.
 * Supports variables, expressions, control flow (if/else, while, for-in, C-style for),
 * user functions, deterministic noise, 3D geometry primitives, and real-time terrain queries
 * with strict step, wall-clock timeout, call-depth, and voxel-count limits.
 */
public final class AedixScriptEngine {

    public static final int DEFAULT_MAX_STEPS = 50_000;
    public static final int HARD_MAX_STEPS = 200_000;
    public static final long DEFAULT_TIMEOUT_MS = 1_500L;
    public static final long HARD_TIMEOUT_MS = 5_000L;
    public static final int DEFAULT_MAX_BLOCKS = 65_536;
    private static final int MAX_CALL_DEPTH = 32;

    private static final Map<String, ScriptBuiltinModule.BuiltinFn> PLUGGABLE_BUILTINS = loadDefaultModules();

    private static Map<String, ScriptBuiltinModule.BuiltinFn> loadDefaultModules() {
        Map<String, ScriptBuiltinModule.BuiltinFn> map = new LinkedHashMap<>();
        List<ScriptBuiltinModule> modules = List.of(
                new TerrainBuiltins(),
                new ArchitectureBuiltins()
        );
        for (ScriptBuiltinModule m : modules) {
            m.register(map);
        }
        return Collections.unmodifiableMap(map);
    }

    @FunctionalInterface
    public interface ColumnSampler {
        TerrainSampler.ColumnSample sample(int worldX, int worldZ);
    }

    @FunctionalInterface
    public interface BlockSampler {
        String sampleBlock(int worldX, int worldY, int worldZ);
    }

    public record ScriptLimits(int maxSteps, long timeoutMs, int maxBlocks) {
        public static ScriptLimits defaults() {
            return new ScriptLimits(DEFAULT_MAX_STEPS, DEFAULT_TIMEOUT_MS, DEFAULT_MAX_BLOCKS);
        }

        public ScriptLimits clamped() {
            return new ScriptLimits(
                    Math.max(100, Math.min(HARD_MAX_STEPS, maxSteps)),
                    Math.max(50L, Math.min(HARD_TIMEOUT_MS, timeoutMs)),
                    Math.max(64, Math.min(DEFAULT_MAX_BLOCKS, maxBlocks))
            );
        }
    }

    public record ScriptResult(
            Map<BlockCoord, String> blocks,
            List<String> logs,
            int stepsExecuted,
            long elapsedMs
    ) {}

    private AedixScriptEngine() {
    }

    public static ScriptResult execute(
            String source,
            RegionBox region,
            TerrainSnapshot terrain,
            ScriptLimits limits
    ) {
        BlockCoord origin = region != null ? region.min() : new BlockCoord(0, 0, 0);
        return execute(source, region, origin, terrain, null, limits);
    }

    public static ScriptResult execute(
            String source,
            RegionBox optionalRegion,
            BlockCoord origin,
            TerrainSnapshot terrain,
            ColumnSampler columnSampler,
            ScriptLimits limits
    ) {
        return execute(source, optionalRegion, origin, terrain, columnSampler, null, limits);
    }

    public static ScriptResult execute(
            String source,
            RegionBox optionalRegion,
            BlockCoord origin,
            TerrainSnapshot terrain,
            ColumnSampler columnSampler,
            BlockSampler blockSampler,
            ScriptLimits limits
    ) {
        if (source == null || source.isBlank()) {
            throw new AedixException(ErrorCode.SCRIPT_ERROR, "Script source cannot be empty");
        }
        BlockCoord effectiveOrigin = origin != null
                ? origin
                : (optionalRegion != null ? optionalRegion.min() : new BlockCoord(0, 0, 0));
        ScriptLimits safeLimits = (limits == null ? ScriptLimits.defaults() : limits).clamped();
        List<Token> tokens = new Lexer(source).tokenize();
        List<Stmt> program = new Parser(tokens).parseProgram();
        RuntimeEnv env = new RuntimeEnv(optionalRegion, effectiveOrigin, terrain, columnSampler, blockSampler, safeLimits);
        env.run(program);
        return new ScriptResult(
                Collections.unmodifiableMap(env.blocks),
                List.copyOf(env.logs),
                env.steps,
                System.currentTimeMillis() - env.startMs
        );
    }

    // ==================== Lexer ====================

    private enum TokType {
        NUMBER, STRING, IDENT,
        LET, FN, IF, ELSE, WHILE, FOR, IN, RETURN, BREAK, CONTINUE, TRUE, FALSE, NULL,
        LPAREN, RPAREN, LBRACE, RBRACE, LBRACKET, RBRACKET, COMMA, SEMICOLON,
        PLUS, MINUS, STAR, SLASH, PERCENT, BANG,
        EQ, EQEQ, BANGEQ, LT, LTE, GT, GTE, ANDAND, OROR,
        EOF
    }

    private record Token(TokType type, String text, int line) {}

    private static final class Lexer {
        private final String src;
        private int pos = 0;
        private int line = 1;

        Lexer(String src) {
            this.src = src;
        }

        List<Token> tokenize() {
            List<Token> out = new ArrayList<>();
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r') {
                    pos++;
                } else if (c == '\n') {
                    line++;
                    pos++;
                } else if (c == '#' || (c == '/' && peek(1) == '/')) {
                    while (pos < src.length() && src.charAt(pos) != '\n') pos++;
                } else if (c == '/' && peek(1) == '*') {
                    pos += 2;
                    while (pos + 1 < src.length() && !(src.charAt(pos) == '*' && src.charAt(pos + 1) == '/')) {
                        if (src.charAt(pos) == '\n') line++;
                        pos++;
                    }
                    pos = Math.min(src.length(), pos + 2);
                } else if (c == '"' || c == '\'') {
                    out.add(readString(c));
                } else if (Character.isDigit(c)) {
                    out.add(readNumber());
                } else if (Character.isLetter(c) || c == '_') {
                    out.add(readIdent());
                } else {
                    out.add(readPunct());
                }
            }
            out.add(new Token(TokType.EOF, "", line));
            return out;
        }

        private char peek(int offset) {
            return pos + offset < src.length() ? src.charAt(pos + offset) : '\0';
        }

        private Token readString(char quote) {
            int startLine = line;
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < src.length() && src.charAt(pos) != quote) {
                char ch = src.charAt(pos++);
                if (ch == '\\' && pos < src.length()) {
                    char esc = src.charAt(pos++);
                    sb.append(switch (esc) {
                        case 'n' -> '\n';
                        case 't' -> '\t';
                        case '"' -> '"';
                        case '\'' -> '\'';
                        case '\\' -> '\\';
                        default -> esc;
                    });
                } else {
                    if (ch == '\n') line++;
                    sb.append(ch);
                }
            }
            if (pos >= src.length()) {
                throw new AedixException(ErrorCode.SCRIPT_ERROR, "Unterminated string literal at line " + startLine);
            }
            pos++;
            return new Token(TokType.STRING, sb.toString(), startLine);
        }

        private Token readNumber() {
            int start = pos;
            while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            if (pos < src.length() && src.charAt(pos) == '.' && Character.isDigit(peek(1))) {
                pos++;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            }
            return new Token(TokType.NUMBER, src.substring(start, pos), line);
        }

        private Token readIdent() {
            int start = pos;
            while (pos < src.length() && (Character.isLetterOrDigit(src.charAt(pos)) || src.charAt(pos) == '_')) pos++;
            String word = src.substring(start, pos);
            TokType type = switch (word) {
                case "let", "var" -> TokType.LET;
                case "fn", "function", "def" -> TokType.FN;
                case "if" -> TokType.IF;
                case "else" -> TokType.ELSE;
                case "while" -> TokType.WHILE;
                case "for" -> TokType.FOR;
                case "in" -> TokType.IN;
                case "return" -> TokType.RETURN;
                case "break" -> TokType.BREAK;
                case "continue" -> TokType.CONTINUE;
                case "true" -> TokType.TRUE;
                case "false" -> TokType.FALSE;
                case "null" -> TokType.NULL;
                default -> TokType.IDENT;
            };
            return new Token(type, word, line);
        }

        private Token readPunct() {
            char c = src.charAt(pos++);
            return switch (c) {
                case '(' -> new Token(TokType.LPAREN, "(", line);
                case ')' -> new Token(TokType.RPAREN, ")", line);
                case '{' -> new Token(TokType.LBRACE, "{", line);
                case '}' -> new Token(TokType.RBRACE, "}", line);
                case '[' -> new Token(TokType.LBRACKET, "[", line);
                case ']' -> new Token(TokType.RBRACKET, "]", line);
                case ',' -> new Token(TokType.COMMA, ",", line);
                case ';' -> new Token(TokType.SEMICOLON, ";", line);
                case '+' -> new Token(TokType.PLUS, "+", line);
                case '-' -> new Token(TokType.MINUS, "-", line);
                case '*' -> new Token(TokType.STAR, "*", line);
                case '/' -> new Token(TokType.SLASH, "/", line);
                case '%' -> new Token(TokType.PERCENT, "%", line);
                case '!' -> match('=') ? new Token(TokType.BANGEQ, "!=", line) : new Token(TokType.BANG, "!", line);
                case '=' -> match('=') ? new Token(TokType.EQEQ, "==", line) : new Token(TokType.EQ, "=", line);
                case '<' -> match('=') ? new Token(TokType.LTE, "<=", line) : new Token(TokType.LT, "<", line);
                case '>' -> match('=') ? new Token(TokType.GTE, ">=", line) : new Token(TokType.GT, ">", line);
                case '&' -> {
                    if (match('&')) yield new Token(TokType.ANDAND, "&&", line);
                    throw new AedixException(ErrorCode.SCRIPT_ERROR, "Unexpected '&' at line " + line);
                }
                case '|' -> {
                    if (match('|')) yield new Token(TokType.OROR, "||", line);
                    throw new AedixException(ErrorCode.SCRIPT_ERROR, "Unexpected '|' at line " + line);
                }
                default -> throw new AedixException(ErrorCode.SCRIPT_ERROR, "Unexpected character '" + c + "' at line " + line);
            };
        }

        private boolean match(char expected) {
            if (pos < src.length() && src.charAt(pos) == expected) {
                pos++;
                return true;
            }
            return false;
        }
    }

    // ==================== AST ====================

    private sealed interface Stmt {
        record Let(String name, Expr init) implements Stmt {}
        record Assign(String name, Expr value) implements Stmt {}
        record ExprStmt(Expr expr) implements Stmt {}
        record Block(List<Stmt> body) implements Stmt {}
        record If(Expr cond, Stmt thenBranch, Stmt elseBranch) implements Stmt {}
        record While(Expr cond, Stmt body) implements Stmt {}
        record ForIn(String varName, Expr iterable, Stmt body) implements Stmt {}
        record ForC(Stmt init, Expr cond, Stmt step, Stmt body) implements Stmt {}
        record FnDecl(String name, List<String> params, List<Stmt> body) implements Stmt {}
        record Return(Expr value) implements Stmt {}
        record Break() implements Stmt {}
        record Continue() implements Stmt {}
    }

    private sealed interface Expr {
        record Literal(Object value) implements Expr {}
        record Var(String name) implements Expr {}
        record ArrayLit(List<Expr> items) implements Expr {}
        record Index(Expr target, Expr index) implements Expr {}
        record Unary(TokType op, Expr right) implements Expr {}
        record Binary(Expr left, TokType op, Expr right) implements Expr {}
        record Call(String name, List<Expr> args) implements Expr {}
    }

    // ==================== Parser ====================

    private static final class Parser {
        private final List<Token> tokens;
        private int pos = 0;

        Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        List<Stmt> parseProgram() {
            List<Stmt> stmts = new ArrayList<>();
            while (!check(TokType.EOF)) {
                if (match(TokType.SEMICOLON)) continue;
                stmts.add(parseStmt());
            }
            return stmts;
        }

        private Stmt parseStmt() {
            if (match(TokType.FN)) return parseFn();
            if (match(TokType.LET)) return parseLet();
            if (match(TokType.IF)) return parseIf();
            if (match(TokType.WHILE)) return parseWhile();
            if (match(TokType.FOR)) return parseFor();
            if (match(TokType.LBRACE)) return new Stmt.Block(parseBlockBody());
            if (match(TokType.RETURN)) {
                Expr val = (!check(TokType.SEMICOLON) && !check(TokType.RBRACE) && !check(TokType.EOF)) ? parseExpr() : null;
                match(TokType.SEMICOLON);
                return new Stmt.Return(val);
            }
            if (match(TokType.BREAK)) {
                match(TokType.SEMICOLON);
                return new Stmt.Break();
            }
            if (match(TokType.CONTINUE)) {
                match(TokType.SEMICOLON);
                return new Stmt.Continue();
            }
            if (check(TokType.IDENT) && peek(1).type() == TokType.EQ) {
                String name = advance().text();
                advance(); // '='
                Expr val = parseExpr();
                match(TokType.SEMICOLON);
                return new Stmt.Assign(name, val);
            }
            Expr e = parseExpr();
            match(TokType.SEMICOLON);
            return new Stmt.ExprStmt(e);
        }

        private Stmt parseFn() {
            String name = expect(TokType.IDENT, "function name").text();
            expect(TokType.LPAREN, "'('");
            List<String> params = new ArrayList<>();
            if (!check(TokType.RPAREN)) {
                do {
                    params.add(expect(TokType.IDENT, "parameter name").text());
                } while (match(TokType.COMMA));
            }
            expect(TokType.RPAREN, "')'");
            expect(TokType.LBRACE, "'{'");
            return new Stmt.FnDecl(name, params, parseBlockBody());
        }

        private Stmt parseLet() {
            String name = expect(TokType.IDENT, "variable name").text();
            expect(TokType.EQ, "'='");
            Expr init = parseExpr();
            match(TokType.SEMICOLON);
            return new Stmt.Let(name, init);
        }

        private Stmt parseIf() {
            boolean paren = match(TokType.LPAREN);
            Expr cond = parseExpr();
            if (paren) expect(TokType.RPAREN, "')'");
            Stmt thenBranch = parseStmt();
            Stmt elseBranch = match(TokType.ELSE) ? parseStmt() : null;
            return new Stmt.If(cond, thenBranch, elseBranch);
        }

        private Stmt parseWhile() {
            boolean paren = match(TokType.LPAREN);
            Expr cond = parseExpr();
            if (paren) expect(TokType.RPAREN, "')'");
            return new Stmt.While(cond, parseStmt());
        }

        private Stmt parseFor() {
            // Support both `for i in range(0, 5) { ... }` and `for (let i = 0; i < 5; i = i + 1) { ... }`
            if (check(TokType.IDENT) && peek(1).type() == TokType.IN) {
                String varName = advance().text();
                advance(); // 'in'
                Expr iterable = parseExpr();
                return new Stmt.ForIn(varName, iterable, parseStmt());
            }
            expect(TokType.LPAREN, "'('");
            if (check(TokType.IDENT) && peek(1).type() == TokType.IN) {
                String varName = advance().text();
                advance(); // 'in'
                Expr iterable = parseExpr();
                expect(TokType.RPAREN, "')'");
                return new Stmt.ForIn(varName, iterable, parseStmt());
            }
            Stmt init = null;
            if (!check(TokType.SEMICOLON)) {
                init = match(TokType.LET) ? parseLetNoSemi() : parseSimpleAssignOrExpr();
            }
            expect(TokType.SEMICOLON, "';'");
            Expr cond = check(TokType.SEMICOLON) ? new Expr.Literal(true) : parseExpr();
            expect(TokType.SEMICOLON, "';'");
            Stmt step = check(TokType.RPAREN) ? null : parseSimpleAssignOrExpr();
            expect(TokType.RPAREN, "')'");
            return new Stmt.ForC(init, cond, step, parseStmt());
        }

        private Stmt parseLetNoSemi() {
            String name = expect(TokType.IDENT, "variable name").text();
            expect(TokType.EQ, "'='");
            return new Stmt.Let(name, parseExpr());
        }

        private Stmt parseSimpleAssignOrExpr() {
            if (check(TokType.IDENT) && peek(1).type() == TokType.EQ) {
                String name = advance().text();
                advance();
                return new Stmt.Assign(name, parseExpr());
            }
            return new Stmt.ExprStmt(parseExpr());
        }

        private List<Stmt> parseBlockBody() {
            List<Stmt> body = new ArrayList<>();
            while (!check(TokType.RBRACE) && !check(TokType.EOF)) {
                if (match(TokType.SEMICOLON)) continue;
                body.add(parseStmt());
            }
            expect(TokType.RBRACE, "'}'");
            return body;
        }

        private Expr parseExpr() {
            return parseOr();
        }

        private Expr parseOr() {
            Expr left = parseAnd();
            while (match(TokType.OROR)) {
                left = new Expr.Binary(left, TokType.OROR, parseAnd());
            }
            return left;
        }

        private Expr parseAnd() {
            Expr left = parseEquality();
            while (match(TokType.ANDAND)) {
                left = new Expr.Binary(left, TokType.ANDAND, parseEquality());
            }
            return left;
        }

        private Expr parseEquality() {
            Expr left = parseComparison();
            while (check(TokType.EQEQ) || check(TokType.BANGEQ)) {
                TokType op = advance().type();
                left = new Expr.Binary(left, op, parseComparison());
            }
            return left;
        }

        private Expr parseComparison() {
            Expr left = parseTerm();
            while (check(TokType.LT) || check(TokType.LTE) || check(TokType.GT) || check(TokType.GTE)) {
                TokType op = advance().type();
                left = new Expr.Binary(left, op, parseTerm());
            }
            return left;
        }

        private Expr parseTerm() {
            Expr left = parseFactor();
            while (check(TokType.PLUS) || check(TokType.MINUS)) {
                TokType op = advance().type();
                left = new Expr.Binary(left, op, parseFactor());
            }
            return left;
        }

        private Expr parseFactor() {
            Expr left = parseUnary();
            while (check(TokType.STAR) || check(TokType.SLASH) || check(TokType.PERCENT)) {
                TokType op = advance().type();
                left = new Expr.Binary(left, op, parseUnary());
            }
            return left;
        }

        private Expr parseUnary() {
            if (check(TokType.MINUS) || check(TokType.BANG)) {
                TokType op = advance().type();
                return new Expr.Unary(op, parseUnary());
            }
            return parsePostfix();
        }

        private Expr parsePostfix() {
            Expr expr = parsePrimary();
            while (match(TokType.LBRACKET)) {
                Expr idx = parseExpr();
                expect(TokType.RBRACKET, "']'");
                expr = new Expr.Index(expr, idx);
            }
            return expr;
        }

        private Expr parsePrimary() {
            Token t = peek(0);
            if (match(TokType.NUMBER)) return new Expr.Literal(Double.parseDouble(t.text()));
            if (match(TokType.STRING)) return new Expr.Literal(t.text());
            if (match(TokType.TRUE)) return new Expr.Literal(true);
            if (match(TokType.FALSE)) return new Expr.Literal(false);
            if (match(TokType.NULL)) return new Expr.Literal(null);
            if (match(TokType.LBRACKET)) {
                List<Expr> items = new ArrayList<>();
                if (!check(TokType.RBRACKET)) {
                    do {
                        items.add(parseExpr());
                    } while (match(TokType.COMMA));
                }
                expect(TokType.RBRACKET, "']'");
                return new Expr.ArrayLit(items);
            }
            if (match(TokType.LPAREN)) {
                Expr inner = parseExpr();
                expect(TokType.RPAREN, "')'");
                return inner;
            }
            if (match(TokType.IDENT)) {
                String name = t.text();
                if (match(TokType.LPAREN)) {
                    List<Expr> args = new ArrayList<>();
                    if (!check(TokType.RPAREN)) {
                        do {
                            args.add(parseExpr());
                        } while (match(TokType.COMMA));
                    }
                    expect(TokType.RPAREN, "')'");
                    return new Expr.Call(name, args);
                }
                return new Expr.Var(name);
            }
            throw new AedixException(ErrorCode.SCRIPT_ERROR,
                    "Unexpected token '" + t.text() + "' at line " + t.line());
        }

        private Token peek(int offset) {
            int i = Math.min(tokens.size() - 1, pos + offset);
            return tokens.get(i);
        }

        private boolean check(TokType type) {
            return peek(0).type() == type;
        }

        private boolean match(TokType type) {
            if (check(type)) {
                pos++;
                return true;
            }
            return false;
        }

        private Token advance() {
            return tokens.get(pos++);
        }

        private Token expect(TokType type, String desc) {
            if (!check(type)) {
                Token got = peek(0);
                throw new AedixException(ErrorCode.SCRIPT_ERROR,
                        "Expected " + desc + " at line " + got.line() + ", got '" + got.text() + "'");
            }
            return advance();
        }
    }

    // ==================== Runtime / Interpreter ====================

    private static final class ReturnSignal extends RuntimeException {
        final Object value;
        ReturnSignal(Object value) { super(null, null, false, false); this.value = value; }
    }

    private static final class BreakSignal extends RuntimeException {
        BreakSignal() { super(null, null, false, false); }
    }

    private static final class ContinueSignal extends RuntimeException {
        ContinueSignal() { super(null, null, false, false); }
    }

    private static final class RuntimeEnv implements ScriptContext {
        private final RegionBox region;
        private final BlockCoord origin;
        private final TerrainSnapshot terrain;
        private final ColumnSampler columnSampler;
        private final BlockSampler blockSampler;
        private final Map<Long, TerrainSampler.ColumnSample> columnCache = new HashMap<>();
        private final Map<BlockCoord, String> worldBlockCache = new HashMap<>();
        private final ScriptLimits limits;
        private final long startMs = System.currentTimeMillis();
        private final long deadlineMs;
        private final Deque<Map<String, Object>> scopes = new ArrayDeque<>();
        private final Map<String, Stmt.FnDecl> functions = new HashMap<>();
        final Map<BlockCoord, String> blocks = new LinkedHashMap<>();
        final List<String> logs = new ArrayList<>();
        int steps = 0;
        int callDepth = 0;

        @Override public RegionBox region() { return region; }
        @Override public BlockCoord origin() { return origin; }
        @Override public void removeBlock(int x, int y, int z) { blocks.remove(new BlockCoord(x, y, z)); }
        @Override public String getBlock(int x, int y, int z) { return blocks.getOrDefault(new BlockCoord(x, y, z), ""); }
        @Override public int groundY(int lx, int lz) {
            TerrainSampler.ColumnSample col = lookupColumn(lx, lz);
            return (col == null || col.groundY() == TerrainSnapshot.NO_GROUND) ? -1 : (col.groundY() - origin.y());
        }
        @Override public int worldGroundY(int lx, int lz) {
            TerrainSampler.ColumnSample col = lookupColumn(lx, lz);
            return (col == null) ? TerrainSnapshot.NO_GROUND : col.groundY();
        }
        @Override public boolean isWater(int lx, int lz) {
            TerrainSampler.ColumnSample col = lookupColumn(lx, lz);
            return col != null && col.water();
        }
        @Override public String worldBlock(int lx, int ly, int lz) { return lookupWorldBlock(lx, ly, lz); }
        @Override public void log(String message) { if (logs.size() < 64 && message != null) logs.add(message); }

        RuntimeEnv(RegionBox region, BlockCoord origin, TerrainSnapshot terrain, ColumnSampler columnSampler, BlockSampler blockSampler, ScriptLimits limits) {
            this.region = region;
            this.origin = origin;
            this.terrain = terrain;
            this.columnSampler = columnSampler;
            this.blockSampler = blockSampler;
            this.limits = limits;
            this.deadlineMs = startMs + limits.timeoutMs();
            this.scopes.push(new HashMap<>());
        }

        private String lookupWorldBlock(int lx, int ly, int lz) {
            if (blockSampler == null) {
                return "minecraft:air";
            }
            int wx = origin.x() + lx;
            int wy = origin.y() + ly;
            int wz = origin.z() + lz;
            BlockCoord key = new BlockCoord(wx, wy, wz);
            return worldBlockCache.computeIfAbsent(key, k -> {
                String id = blockSampler.sampleBlock(k.x(), k.y(), k.z());
                return (id == null || id.isBlank()) ? "minecraft:air" : id;
            });
        }

        private TerrainSampler.ColumnSample lookupColumn(int lx, int lz) {
            int wx = origin.x() + lx;
            int wz = origin.z() + lz;
            if (terrain != null) {
                int tx = wx - terrain.region().min().x();
                int tz = wz - terrain.region().min().z();
                if (tx >= 0 && tx < terrain.region().sizeX() && tz >= 0 && tz < terrain.region().sizeZ()) {
                    int gy = terrain.groundY(tx, tz);
                    if (gy != TerrainSnapshot.NO_GROUND || columnSampler == null) {
                        return new TerrainSampler.ColumnSample(gy, terrain.isWater(tx, tz), null, 0);
                    }
                }
            }
            if (columnSampler != null) {
                long key = (((long) wx) << 32) ^ (wz & 0xFFFFFFFFL);
                return columnCache.computeIfAbsent(key, k -> columnSampler.sample(wx, wz));
            }
            return null;
        }

        void run(List<Stmt> program) {
            for (Stmt s : program) {
                if (s instanceof Stmt.FnDecl fn) {
                    functions.put(fn.name(), fn);
                }
            }
            for (Stmt s : program) {
                if (!(s instanceof Stmt.FnDecl)) {
                    exec(s);
                }
            }
        }

        @Override
        public void tick() {
            steps++;
            if (steps > limits.maxSteps()) {
                throw new AedixException(ErrorCode.SCRIPT_LIMIT_EXCEEDED,
                        "Script exceeded max execution steps (" + limits.maxSteps() + ")");
            }
            if ((steps & 255) == 0 && System.currentTimeMillis() > deadlineMs) {
                throw new AedixException(ErrorCode.SCRIPT_LIMIT_EXCEEDED,
                        "Script exceeded execution timeout (" + limits.timeoutMs() + "ms)");
            }
        }

        private void exec(Stmt stmt) {
            tick();
            switch (stmt) {
                case Stmt.Let(String name, Expr init) -> scopes.peek().put(name, eval(init));
                case Stmt.Assign(String name, Expr value) -> assignVar(name, eval(value));
                case Stmt.ExprStmt(Expr expr) -> eval(expr);
                case Stmt.Block(List<Stmt> body) -> {
                    scopes.push(new HashMap<>());
                    try {
                        for (Stmt s : body) exec(s);
                    } finally {
                        scopes.pop();
                    }
                }
                case Stmt.If(Expr cond, Stmt thenB, Stmt elseB) -> {
                    if (isTruthy(eval(cond))) exec(thenB);
                    else if (elseB != null) exec(elseB);
                }
                case Stmt.While(Expr cond, Stmt body) -> {
                    while (isTruthy(eval(cond))) {
                        tick();
                        try {
                            exec(body);
                        } catch (BreakSignal b) {
                            break;
                        } catch (ContinueSignal ignored) {
                        }
                    }
                }
                case Stmt.ForIn(String varName, Expr iterableExpr, Stmt body) -> {
                    Object iterObj = eval(iterableExpr);
                    if (!(iterObj instanceof List<?> list)) {
                        throw new AedixException(ErrorCode.SCRIPT_ERROR, "for-in requires an array or range(...)");
                    }
                    scopes.push(new HashMap<>());
                    try {
                        for (Object item : list) {
                            tick();
                            scopes.peek().put(varName, item);
                            try {
                                exec(body);
                            } catch (BreakSignal b) {
                                break;
                            } catch (ContinueSignal ignored) {
                            }
                        }
                    } finally {
                        scopes.pop();
                    }
                }
                case Stmt.ForC(Stmt init, Expr cond, Stmt step, Stmt body) -> {
                    scopes.push(new HashMap<>());
                    try {
                        if (init != null) exec(init);
                        while (isTruthy(eval(cond))) {
                            tick();
                            try {
                                exec(body);
                            } catch (BreakSignal b) {
                                break;
                            } catch (ContinueSignal ignored) {
                            }
                            if (step != null) exec(step);
                        }
                    } finally {
                        scopes.pop();
                    }
                }
                case Stmt.FnDecl fn -> functions.put(fn.name(), fn);
                case Stmt.Return(Expr value) -> throw new ReturnSignal(value == null ? null : eval(value));
                case Stmt.Break ignored -> throw new BreakSignal();
                case Stmt.Continue ignored -> throw new ContinueSignal();
            }
        }

        private Object eval(Expr expr) {
            tick();
            return switch (expr) {
                case Expr.Literal(Object value) -> value;
                case Expr.Var(String name) -> lookupVar(name);
                case Expr.ArrayLit(List<Expr> items) -> {
                    List<Object> list = new ArrayList<>(items.size());
                    for (Expr e : items) list.add(eval(e));
                    yield list;
                }
                case Expr.Index(Expr target, Expr indexExpr) -> {
                    Object t = eval(target);
                    int idx = asInt(eval(indexExpr));
                    if (t instanceof List<?> list) {
                        if (idx < 0 || idx >= list.size()) {
                            throw new AedixException(ErrorCode.SCRIPT_ERROR, "Array index out of bounds: " + idx);
                        }
                        yield list.get(idx);
                    }
                    throw new AedixException(ErrorCode.SCRIPT_ERROR, "Indexing requires an array");
                }
                case Expr.Unary(TokType op, Expr right) -> {
                    Object r = eval(right);
                    yield switch (op) {
                        case MINUS -> -asNum(r);
                        case BANG -> !isTruthy(r);
                        default -> throw new AedixException(ErrorCode.SCRIPT_ERROR, "Unsupported unary op: " + op);
                    };
                }
                case Expr.Binary(Expr left, TokType op, Expr right) -> evalBinary(left, op, right);
                case Expr.Call(String name, List<Expr> argExprs) -> {
                    List<Object> args = new ArrayList<>(argExprs.size());
                    for (Expr a : argExprs) args.add(eval(a));
                    yield invokeFunction(name, args);
                }
            };
        }

        private Object evalBinary(Expr leftExpr, TokType op, Expr rightExpr) {
            if (op == TokType.ANDAND) {
                return isTruthy(eval(leftExpr)) && isTruthy(eval(rightExpr));
            }
            if (op == TokType.OROR) {
                return isTruthy(eval(leftExpr)) || isTruthy(eval(rightExpr));
            }
            Object l = eval(leftExpr);
            Object r = eval(rightExpr);
            return switch (op) {
                case PLUS -> (l instanceof String || r instanceof String)
                        ? formatVal(l) + formatVal(r)
                        : asNum(l) + asNum(r);
                case MINUS -> asNum(l) - asNum(r);
                case STAR -> asNum(l) * asNum(r);
                case SLASH -> {
                    double d = asNum(r);
                    if (d == 0.0) throw new AedixException(ErrorCode.SCRIPT_ERROR, "Division by zero");
                    yield asNum(l) / d;
                }
                case PERCENT -> {
                    double d = asNum(r);
                    if (d == 0.0) throw new AedixException(ErrorCode.SCRIPT_ERROR, "Modulo by zero");
                    yield asNum(l) % d;
                }
                case EQEQ -> Objects.equals(l, r);
                case BANGEQ -> !Objects.equals(l, r);
                case LT -> asNum(l) < asNum(r);
                case LTE -> asNum(l) <= asNum(r);
                case GT -> asNum(l) > asNum(r);
                case GTE -> asNum(l) >= asNum(r);
                default -> throw new AedixException(ErrorCode.SCRIPT_ERROR, "Unsupported binary op: " + op);
            };
        }

        private Object invokeFunction(String name, List<Object> args) {
            // Pluggable built-in modules (TerrainBuiltins, ArchitectureBuiltins, ...)
            ScriptBuiltinModule.BuiltinFn moduleFn = PLUGGABLE_BUILTINS.get(name);
            if (moduleFn != null) {
                return moduleFn.invoke(this, args);
            }
            // Core built-in functions
            switch (name) {
                case "sizeX" -> { return region != null ? (double) region.sizeX() : 0.0; }
                case "sizeY" -> { return region != null ? (double) region.sizeY() : 0.0; }
                case "sizeZ" -> { return region != null ? (double) region.sizeZ() : 0.0; }
                case "groundY" -> {
                    reqArgs(name, args, 2);
                    TerrainSampler.ColumnSample col = lookupColumn(asInt(args.get(0)), asInt(args.get(1)));
                    if (col == null || col.groundY() == TerrainSnapshot.NO_GROUND) {
                        return -1.0;
                    }
                    return (double) (col.groundY() - origin.y());
                }
                case "worldGroundY" -> {
                    reqArgs(name, args, 2);
                    TerrainSampler.ColumnSample col = lookupColumn(asInt(args.get(0)), asInt(args.get(1)));
                    if (col == null || col.groundY() == TerrainSnapshot.NO_GROUND) {
                        return -9999.0;
                    }
                    return (double) col.groundY();
                }
                case "isWater" -> {
                    reqArgs(name, args, 2);
                    TerrainSampler.ColumnSample col = lookupColumn(asInt(args.get(0)), asInt(args.get(1)));
                    return col != null && col.water();
                }
                case "worldBlock" -> {
                    reqArgs(name, args, 3);
                    return lookupWorldBlock(asInt(args.get(0)), asInt(args.get(1)), asInt(args.get(2)));
                }
                case "set" -> {
                    reqArgs(name, args, 4);
                    putBlock(asInt(args.get(0)), asInt(args.get(1)), asInt(args.get(2)), asStr(args.get(3)));
                    return null;
                }
                case "clear" -> {
                    reqArgs(name, args, 3);
                    blocks.remove(new BlockCoord(asInt(args.get(0)), asInt(args.get(1)), asInt(args.get(2))));
                    return null;
                }
                case "get" -> {
                    reqArgs(name, args, 3);
                    return blocks.getOrDefault(new BlockCoord(asInt(args.get(0)), asInt(args.get(1)), asInt(args.get(2))), "");
                }
                case "fill" -> {
                    reqArgs(name, args, 7);
                    fillBox(asInt(args.get(0)), asInt(args.get(1)), asInt(args.get(2)),
                            asInt(args.get(3)), asInt(args.get(4)), asInt(args.get(5)), asStr(args.get(6)), false);
                    return null;
                }
                case "hollow" -> {
                    reqArgs(name, args, 7);
                    fillBox(asInt(args.get(0)), asInt(args.get(1)), asInt(args.get(2)),
                            asInt(args.get(3)), asInt(args.get(4)), asInt(args.get(5)), asStr(args.get(6)), true);
                    return null;
                }
                case "line" -> {
                    reqArgs(name, args, 7);
                    drawLine(asInt(args.get(0)), asInt(args.get(1)), asInt(args.get(2)),
                            asInt(args.get(3)), asInt(args.get(4)), asInt(args.get(5)), asStr(args.get(6)));
                    return null;
                }
                case "cylinder" -> {
                    if (args.size() < 6 || args.size() > 7) {
                        throw new AedixException(ErrorCode.SCRIPT_ERROR, "cylinder expects 6 or 7 arguments");
                    }
                    boolean hollow = args.size() == 7 && isTruthy(args.get(6));
                    drawCylinder(asInt(args.get(0)), asInt(args.get(1)), asInt(args.get(2)),
                            asNum(args.get(3)), asInt(args.get(4)), asStr(args.get(5)), hollow);
                    return null;
                }
                case "arch" -> {
                    reqArgs(name, args, 8);
                    drawArch(asInt(args.get(0)), asInt(args.get(1)), asInt(args.get(2)),
                            asInt(args.get(3)), asInt(args.get(4)), asInt(args.get(5)),
                            asNum(args.get(6)), asStr(args.get(7)));
                    return null;
                }
                case "bezier" -> {
                    reqArgs(name, args, 11);
                    drawBezier(asNum(args.get(0)), asNum(args.get(1)), asNum(args.get(2)),
                            asNum(args.get(3)), asNum(args.get(4)), asNum(args.get(5)),
                            asNum(args.get(6)), asNum(args.get(7)), asNum(args.get(8)),
                            asInt(args.get(9)), asStr(args.get(10)));
                    return null;
                }
                case "palettePick" -> {
                    reqArgs(name, args, 4);
                    if (!(args.get(0) instanceof List<?> list) || list.isEmpty()) {
                        throw new AedixException(ErrorCode.SCRIPT_ERROR, "palettePick expects a non-empty array");
                    }
                    double n = hashNoise(asInt(args.get(1)), asInt(args.get(2)), asInt(args.get(3)));
                    int idx = Math.min(list.size() - 1, (int) (n * list.size()));
                    return asStr(list.get(idx));
                }
                case "paletteGradient" -> {
                    if (args.size() < 2 || args.size() > 5) {
                        throw new AedixException(ErrorCode.SCRIPT_ERROR,
                                "paletteGradient expects 2 to 5 arguments: (fromBlock, toBlock[, steps, scope, tag])");
                    }
                    String from = asStr(args.get(0));
                    String to = asStr(args.get(1));
                    int steps = args.size() >= 3 ? asInt(args.get(2)) : 5;
                    String scope = args.size() >= 4 && args.get(3) != null ? asStr(args.get(3)) : "survival";
                    String tag = args.size() >= 5 && args.get(4) != null ? asStr(args.get(4)) : null;
                    Map<String, Object> grad = io.github.oftx.aedix.core.palette.PaletteService.gradient(from, to, steps, scope, tag);
                    @SuppressWarnings("unchecked")
                    List<String> blocks = (List<String>) grad.get("blocks");
                    return new ArrayList<Object>(blocks);
                }
                case "paletteFamily" -> {
                    reqArgs(name, args, 2);
                    String block = asStr(args.get(0));
                    String variant = asStr(args.get(1)).trim().toLowerCase();
                    Map<String, Object> fam = io.github.oftx.aedix.core.palette.PaletteService.family(block);
                    @SuppressWarnings("unchecked")
                    Map<String, String> variants = (Map<String, String>) fam.get("variants");
                    if (variants != null && variants.containsKey(variant)) {
                        return variants.get(variant);
                    }
                    @SuppressWarnings("unchecked")
                    Map<String, String> fallbacks = (Map<String, String>) fam.get("color_matched_fallbacks");
                    if (fallbacks != null && fallbacks.containsKey(variant)) {
                        return fallbacks.get(variant);
                    }
                    return "";
                }
                case "noise2d" -> {
                    reqArgs(name, args, 2);
                    return hashNoise(asInt(args.get(0)), 0, asInt(args.get(1)));
                }
                case "range" -> {
                    if (args.size() < 2 || args.size() > 3) {
                        throw new AedixException(ErrorCode.SCRIPT_ERROR, "range expects 2 or 3 arguments");
                    }
                    int start = asInt(args.get(0));
                    int end = asInt(args.get(1));
                    int step = args.size() == 3 ? asInt(args.get(2)) : 1;
                    if (step == 0) throw new AedixException(ErrorCode.SCRIPT_ERROR, "range step cannot be 0");
                    List<Object> out = new ArrayList<>();
                    if (step > 0) {
                        for (int i = start; i < end; i += step) {
                            tick();
                            out.add((double) i);
                        }
                    } else {
                        for (int i = start; i > end; i += step) {
                            tick();
                            out.add((double) i);
                        }
                    }
                    return out;
                }
                case "len" -> {
                    reqArgs(name, args, 1);
                    Object v = args.get(0);
                    if (v instanceof List<?> list) return (double) list.size();
                    if (v instanceof String s) return (double) s.length();
                    return 0.0;
                }
                case "floor" -> { reqArgs(name, args, 1); return Math.floor(asNum(args.get(0))); }
                case "ceil" -> { reqArgs(name, args, 1); return Math.ceil(asNum(args.get(0))); }
                case "round" -> { reqArgs(name, args, 1); return (double) Math.round(asNum(args.get(0))); }
                case "abs" -> { reqArgs(name, args, 1); return Math.abs(asNum(args.get(0))); }
                case "min" -> { reqArgs(name, args, 2); return Math.min(asNum(args.get(0)), asNum(args.get(1))); }
                case "max" -> { reqArgs(name, args, 2); return Math.max(asNum(args.get(0)), asNum(args.get(1))); }
                case "clamp" -> { reqArgs(name, args, 3); return Math.max(asNum(args.get(1)), Math.min(asNum(args.get(2)), asNum(args.get(0)))); }
                case "sin" -> { reqArgs(name, args, 1); return Math.sin(asNum(args.get(0))); }
                case "cos" -> { reqArgs(name, args, 1); return Math.cos(asNum(args.get(0))); }
                case "sqrt" -> { reqArgs(name, args, 1); return Math.sqrt(asNum(args.get(0))); }
                case "pow" -> { reqArgs(name, args, 2); return Math.pow(asNum(args.get(0)), asNum(args.get(1))); }
                case "log" -> {
                    if (logs.size() < 64) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < args.size(); i++) {
                            if (i > 0) sb.append(' ');
                            sb.append(formatVal(args.get(i)));
                        }
                        logs.add(sb.toString());
                    }
                    return null;
                }
                default -> { /* fall through to user functions */ }
            }

            Stmt.FnDecl fn = functions.get(name);
            if (fn == null) {
                throw new AedixException(ErrorCode.SCRIPT_ERROR, "Unknown function: " + name);
            }
            if (args.size() != fn.params().size()) {
                throw new AedixException(ErrorCode.SCRIPT_ERROR,
                        "Function '" + name + "' expects " + fn.params().size() + " args, got " + args.size());
            }
            if (++callDepth > MAX_CALL_DEPTH) {
                throw new AedixException(ErrorCode.SCRIPT_LIMIT_EXCEEDED,
                        "Max recursion depth exceeded (" + MAX_CALL_DEPTH + ")");
            }
            Map<String, Object> frame = new HashMap<>();
            for (int i = 0; i < fn.params().size(); i++) {
                frame.put(fn.params().get(i), args.get(i));
            }
            scopes.push(frame);
            try {
                for (Stmt s : fn.body()) exec(s);
                return null;
            } catch (ReturnSignal ret) {
                return ret.value;
            } finally {
                scopes.pop();
                callDepth--;
            }
        }

        @Override
        public void putBlock(int x, int y, int z, String block) {
            if (region != null && (x < 0 || x >= region.sizeX() || y < 0 || y >= region.sizeY() || z < 0 || z >= region.sizeZ())) {
                return; // Clip to optional manual selection bounds when active
            }
            BlockCoord coord = new BlockCoord(x, y, z);
            if (!blocks.containsKey(coord) && blocks.size() >= limits.maxBlocks()) {
                throw new AedixException(ErrorCode.SCRIPT_LIMIT_EXCEEDED,
                        "Script exceeded max placed blocks (" + limits.maxBlocks() + ")");
            }
            blocks.put(coord, block);
        }

        private void fillBox(int x1, int y1, int z1, int x2, int y2, int z2, String block, boolean hollow) {
            int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
            int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
            int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        tick();
                        if (hollow && x > minX && x < maxX && y > minY && y < maxY && z > minZ && z < maxZ) {
                            continue;
                        }
                        putBlock(x, y, z, block);
                    }
                }
            }
        }

        private void drawLine(int x1, int y1, int z1, int x2, int y2, int z2, String block) {
            int stepsCount = Math.max(Math.abs(x2 - x1), Math.max(Math.abs(y2 - y1), Math.abs(z2 - z1)));
            if (stepsCount == 0) {
                putBlock(x1, y1, z1, block);
                return;
            }
            for (int i = 0; i <= stepsCount; i++) {
                tick();
                double t = (double) i / stepsCount;
                int x = (int) Math.round(x1 + (x2 - x1) * t);
                int y = (int) Math.round(y1 + (y2 - y1) * t);
                int z = (int) Math.round(z1 + (z2 - z1) * t);
                putBlock(x, y, z, block);
            }
        }

        private void drawCylinder(int cx, int y1, int cz, double radius, int height, String block, boolean hollow) {
            int r = (int) Math.ceil(radius);
            double r2 = radius * radius;
            double inner2 = Math.max(0.0, (radius - 1.0) * (radius - 1.0));
            for (int dy = 0; dy < height; dy++) {
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        tick();
                        double d2 = dx * dx + dz * dz;
                        if (d2 <= r2 && (!hollow || d2 >= inner2)) {
                            putBlock(cx + dx, y1 + dy, cz + dz, block);
                        }
                    }
                }
            }
        }

        private void drawArch(int x1, int y1, int z1, int x2, int y2, int z2, double archHeight, String block) {
            int segs = Math.max(8, (int) Math.ceil(Math.hypot(x2 - x1, z2 - z1) * 3));
            for (int i = 0; i <= segs; i++) {
                tick();
                double t = (double) i / segs;
                double x = x1 + (x2 - x1) * t;
                double z = z1 + (z2 - z1) * t;
                double y = y1 + (y2 - y1) * t + Math.sin(t * Math.PI) * archHeight;
                putBlock((int) Math.round(x), (int) Math.round(y), (int) Math.round(z), block);
            }
        }

        private void drawBezier(
                double x0, double y0, double z0,
                double x1, double y1, double z1,
                double x2, double y2, double z2,
                int samples, String block
        ) {
            int count = Math.max(2, Math.min(1000, samples));
            for (int i = 0; i <= count; i++) {
                tick();
                double t = (double) i / count;
                double u = 1.0 - t;
                double x = u * u * x0 + 2 * u * t * x1 + t * t * x2;
                double y = u * u * y0 + 2 * u * t * y1 + t * t * y2;
                double z = u * u * z0 + 2 * u * t * z1 + t * t * z2;
                putBlock((int) Math.round(x), (int) Math.round(y), (int) Math.round(z), block);
            }
        }

        private static double hashNoise(int x, int y, int z) {
            long h = x * 374761393L + y * 668265263L + z * 2147483647L;
            h = (h ^ (h >> 13)) * 1274126177L;
            h = h ^ (h >> 16);
            return (h & 0xFFFFL) / 65536.0;
        }

        private Object lookupVar(String name) {
            for (Map<String, Object> scope : scopes) {
                if (scope.containsKey(name)) return scope.get(name);
            }
            throw new AedixException(ErrorCode.SCRIPT_ERROR, "Undefined variable: " + name);
        }

        private void assignVar(String name, Object value) {
            for (Map<String, Object> scope : scopes) {
                if (scope.containsKey(name)) {
                    scope.put(name, value);
                    return;
                }
            }
            scopes.peek().put(name, value);
        }

        private static void reqArgs(String fn, List<Object> args, int expected) {
            if (args.size() != expected) {
                throw new AedixException(ErrorCode.SCRIPT_ERROR,
                        "Built-in '" + fn + "' expects " + expected + " argument(s), got " + args.size());
            }
        }

        private static double asNum(Object o) {
            if (o instanceof Number n) return n.doubleValue();
            throw new AedixException(ErrorCode.SCRIPT_ERROR, "Expected number, got: " + o);
        }

        private static int asInt(Object o) {
            return (int) Math.floor(asNum(o));
        }

        private static String asStr(Object o) {
            if (o == null) throw new AedixException(ErrorCode.SCRIPT_ERROR, "Expected string, got null");
            return formatVal(o);
        }

        private static boolean isTruthy(Object o) {
            if (o == null) return false;
            if (o instanceof Boolean b) return b;
            if (o instanceof Number n) return n.doubleValue() != 0.0;
            if (o instanceof String s) return !s.isEmpty();
            if (o instanceof List<?> l) return !l.isEmpty();
            return true;
        }

        private static String formatVal(Object o) {
            if (o == null) return "null";
            if (o instanceof Double d && d == Math.rint(d) && !Double.isInfinite(d)) {
                return String.valueOf(d.longValue());
            }
            return String.valueOf(o);
        }
    }
}
