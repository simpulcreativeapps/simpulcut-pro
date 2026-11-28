#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Ports gl-transitions GLSL files to SimpulCut transition packages.

A gl-transition is a GLSL ES function `vec4 transition(vec2 uv)` reading the
two pictures through `getFromColor` / `getToColor`, the cut's `progress` and
the frame's `ratio`, with its knobs as `uniform`s annotated by comments. A
package of ours is `effect.toml` (the manifest: id, name, category, knobs)
and `effect.wgsl` (a `Params` struct and
`fn transition(uv: vec2<f32>, progress: f32) -> vec4<f32>`), with the host's
prelude stitched around it by concat-effects.

This is a small compiler for the subset of GLSL the collection is written in:
it tokenises, parses to a tree, resolves names through scopes and prints
WGSL. GLSL's texture origin is the bottom-left corner and ours the top-left,
so the port flips `uv.y` on the way in and on every picture read: the shader
sees exactly the coordinates it was written for.

Usage: port.py <gl-transitions/transitions> <out packages dir> <list.toml>
The list names each file to port with its id, display name, category and
order; the source's own header gives the author and licence, and a file
without `License: MIT` is refused.
"""

import json
import re
import sys
from pathlib import Path

# ── tokens ──────────────────────────────────────────────────────────────

TOKEN = re.compile(
    r"""
    (?P<ws>\s+)
  | (?P<lc>//[^\n]*)
  | (?P<bc>/\*.*?\*/)
  | (?P<pp>\#[^\n]*)
  | (?P<num>(?:\d+\.\d*|\.\d+|\d+)(?:[eE][+-]?\d+)?[fF]?)
  | (?P<id>[A-Za-z_][A-Za-z0-9_]*)
  | (?P<op><<=|>>=|\+\+|--|<=|>=|==|!=|&&|\|\||\+=|-=|\*=|/=|%=|&=|\|=|\^=|<<|>>|[-+*/%<>=!~&|^?:;,.(){}\[\]])
    """,
    re.S | re.X,
)


class Tok:
    def __init__(self, kind, text):
        self.kind, self.text = kind, text

    def __repr__(self):
        return f"{self.kind}:{self.text}"


def tokenize(src):
    out, pos = [], 0
    while pos < len(src):
        m = TOKEN.match(src, pos)
        if not m:
            raise SyntaxError(f"bad character at {src[pos:pos+30]!r}")
        pos = m.end()
        kind = m.lastgroup
        if kind in ("ws", "lc", "bc"):
            continue
        out.append(Tok(kind, m.group(kind)))
    out.append(Tok("eof", ""))
    return out


# ── types ───────────────────────────────────────────────────────────────

TYPES = {
    "void": None,
    "float": "f32",
    "int": "i32",
    "bool": "bool",
    "vec2": "vec2<f32>",
    "vec3": "vec3<f32>",
    "vec4": "vec4<f32>",
    "ivec2": "vec2<i32>",
    "ivec3": "vec3<i32>",
    "ivec4": "vec4<i32>",
    "bvec2": "vec2<bool>",
    "bvec3": "vec3<bool>",
    "bvec4": "vec4<bool>",
    "mat2": "mat2x2<f32>",
    "mat3": "mat3x3<f32>",
    "mat4": "mat4x4<f32>",
}
QUALIFIERS = {"in", "const", "highp", "mediump", "lowp", "precision", "uniform"}

WGSL_RESERVED = set(
    """alias break case const const_assert continue continuing default diagnostic discard else enable
false fn for if let loop override requires return struct switch true var while NULL Self abstract
active alignas alignof as asm asm_fragment async attribute auto await become binding_array cast catch
class co_await co_return co_yield coherent column_major common compile compile_fragment concept
const_cast consteval constexpr constinit crate debugger decltype delete demote demote_to_helper do
dynamic_cast enum explicit export extends extern external fallthrough filter final finally friend
from fxgroup get goto groupshared highp impl implements import inline instanceof interface layout
lowp macro macro_rules match mediump meta mod module move mut mutable namespace new nil noexcept
noinline nointerpolation noperspective null nullptr of operator package packoffset partition pass
patch pixelfragment precise precision premerge priv protected pub public readonly ref regardless
register reinterpret_cast require resource restrict self set shared sizeof smooth snorm static
static_assert static_cast std subroutine super target template this thread_local throw trait try
type typedef typeid typename typeof union unless unorm unsafe unsized use using varying virtual
volatile wgsl where with writeonly yield
frame params source texture sampler f32 i32 u32 vec2 vec3 vec4 mat2x2 mat3x3 mat4x4 array bool
from_at to_at sample""".split()
)

# GLSL builtins renamed in WGSL; everything else common keeps its name.
FUNCS = {
    "inversesqrt": "inverseSqrt",
    "dFdx": "dpdx",
    "dFdy": "dpdy",
}


# ── tree ────────────────────────────────────────────────────────────────


class N:
    def __init__(self, kind, **kw):
        self.kind = kind
        self.__dict__.update(kw)


class Parser:
    def __init__(self, toks):
        self.t, self.i = toks, 0

    def peek(self, k=0):
        return self.t[self.i + k]

    def next(self):
        tok = self.t[self.i]
        self.i += 1
        return tok

    def accept(self, text):
        if self.peek().text == text and self.peek().kind in ("op", "id"):
            self.i += 1
            return True
        return False

    def expect(self, text):
        tok = self.next()
        if tok.text != text:
            raise SyntaxError(f"expected {text!r}, got {tok.text!r} near {self.context()}")
        return tok

    def context(self):
        return " ".join(t.text for t in self.t[max(0, self.i - 6) : self.i + 6])

    def is_type(self, k=0):
        tok = self.peek(k)
        return tok.kind == "id" and tok.text in TYPES

    # ── top level

    def unit(self):
        items = []
        while self.peek().kind != "eof":
            tok = self.peek()
            if tok.kind == "pp":
                self.next()
                m = re.match(r"#\s*define\s+([A-Za-z_]\w*)\s+(.+)$", tok.text)
                if m:
                    expr = Parser(tokenize(m.group(2)) ).expr()
                    items.append(N("const", type=None, name=m.group(1), value=expr))
                elif re.match(r"#\s*define\s+\w+\(", tok.text):
                    raise SyntaxError("function-like macros are not ported")
                elif re.match(r"#\s*(ifdef|ifndef|if|else|endif|elif)", tok.text):
                    raise SyntaxError("preprocessor conditionals are not ported")
                continue
            if tok.text == "precision":
                while self.next().text != ";":
                    pass
                continue
            if tok.text == "uniform":
                self.next()
                ty = self.next().text
                name = self.next().text
                self.expect(";")
                items.append(N("uniform", type=ty, name=name))
                continue
            const = False
            while self.peek().text in QUALIFIERS:
                if self.next().text == "const":
                    const = True
            if not self.is_type():
                raise SyntaxError(f"expected a type at {self.context()}")
            ty = self.next().text
            name = self.next().text
            if self.peek().text == "(":
                params = self.params()
                if self.accept(";"):
                    continue  # a prototype
                body = self.block()
                items.append(N("fn", ret=ty, name=name, params=params, body=body))
            else:
                # one or more module constants
                while True:
                    if self.peek().text == "[":
                        raise SyntaxError("arrays are not ported")
                    self.expect("=")
                    value = self.expr_no_comma()
                    items.append(N("const", type=ty, name=name, value=value))
                    if self.accept(","):
                        name = self.next().text
                        continue
                    self.expect(";")
                    break
        return items

    def params(self):
        self.expect("(")
        out = []
        if self.accept(")"):
            return out
        while True:
            while self.peek().text in ("in", "const", "highp", "mediump", "lowp"):
                self.next()
            if self.peek().text in ("out", "inout"):
                raise SyntaxError("out parameters are not ported")
            ty = self.next().text
            if ty == "void" and self.peek().text == ")":
                break
            name = self.next().text
            out.append((ty, name))
            if self.accept(")"):
                break
            self.expect(",")
        return out

    # ── statements

    def block(self):
        self.expect("{")
        out = []
        while not self.accept("}"):
            out.append(self.stmt())
        return N("block", body=out)

    def stmt(self):
        tok = self.peek()
        if tok.text == "{":
            return self.block()
        if tok.text == "if":
            self.next()
            self.expect("(")
            cond = self.expr()
            self.expect(")")
            then = self.stmt()
            other = self.stmt() if self.accept("else") else None
            return N("if", cond=cond, then=then, other=other)
        if tok.text == "for":
            self.next()
            self.expect("(")
            init = None if self.peek().text == ";" else self.simple()
            self.expect(";")
            cond = None if self.peek().text == ";" else self.expr()
            self.expect(";")
            step = None if self.peek().text == ")" else self.expr()
            self.expect(")")
            body = self.stmt()
            return N("for", init=init, cond=cond, step=step, body=body)
        if tok.text == "while":
            self.next()
            self.expect("(")
            cond = self.expr()
            self.expect(")")
            return N("while", cond=cond, body=self.stmt())
        if tok.text == "return":
            self.next()
            value = None if self.peek().text == ";" else self.expr()
            self.expect(";")
            return N("return", value=value)
        if tok.text in ("break", "continue"):
            self.next()
            self.expect(";")
            return N(tok.text)
        if tok.text == "discard":
            raise SyntaxError("discard is not ported")
        node = self.simple()
        self.expect(";")
        return node

    def simple(self):
        """A declaration or an expression statement, without its `;`."""
        const = False
        while self.peek().text in ("const", "highp", "mediump", "lowp"):
            if self.next().text == "const":
                const = True
        if self.is_type() and self.peek(1).kind == "id":
            ty = self.next().text
            decls = []
            while True:
                name = self.next().text
                if self.peek().text == "[":
                    raise SyntaxError("arrays are not ported")
                value = self.expr_no_comma() if self.accept("=") else None
                decls.append((name, value))
                if not self.accept(","):
                    break
            return N("decl", type=ty, decls=decls, const=const)
        return N("expr", value=self.expr())

    # ── expressions (precedence climbing)

    BINARY = [
        ["||"],
        ["^^"],
        ["&&"],
        ["|"],
        ["^"],
        ["&"],
        ["==", "!="],
        ["<", ">", "<=", ">="],
        ["<<", ">>"],
        ["+", "-"],
        ["*", "/", "%"],
    ]
    ASSIGN = {"=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>="}

    def expr(self):
        node = self.expr_no_comma()
        if self.peek().text == ",":
            items = [node]
            while self.accept(","):
                items.append(self.expr_no_comma())
            return N("seq", items=items)
        return node

    def expr_no_comma(self):
        left = self.ternary()
        if self.peek().text in self.ASSIGN:
            op = self.next().text
            right = self.expr_no_comma()
            return N("assign", op=op, target=left, value=right)
        return left

    def ternary(self):
        cond = self.binary(0)
        if self.accept("?"):
            a = self.expr_no_comma()
            self.expect(":")
            b = self.expr_no_comma()
            return N("ternary", cond=cond, a=a, b=b)
        return cond

    def binary(self, level):
        if level == len(self.BINARY):
            return self.unary()
        left = self.binary(level + 1)
        while self.peek().kind == "op" and self.peek().text in self.BINARY[level]:
            op = self.next().text
            right = self.binary(level + 1)
            left = N("bin", op=op, a=left, b=right)
        return left

    def unary(self):
        tok = self.peek()
        if tok.kind == "op" and tok.text in ("-", "+", "!", "~"):
            self.next()
            return N("un", op=tok.text, a=self.unary())
        if tok.kind == "op" and tok.text in ("++", "--"):
            self.next()
            return N("pre", op=tok.text, a=self.unary())
        return self.postfix()

    def postfix(self):
        node = self.primary()
        while True:
            if self.accept("."):
                node = N("member", a=node, name=self.next().text)
            elif self.peek().text == "[":
                self.next()
                index = self.expr()
                self.expect("]")
                node = N("index", a=node, i=index)
            elif self.peek().text in ("++", "--") and self.peek().kind == "op":
                node = N("post", op=self.next().text, a=node)
            else:
                return node

    def primary(self):
        tok = self.next()
        if tok.kind == "num":
            return N("num", text=tok.text)
        if tok.text in ("true", "false"):
            return N("bool", text=tok.text)
        if tok.text == "(":
            node = self.expr()
            self.expect(")")
            return N("paren", a=node)
        if tok.kind == "id":
            if self.peek().text == "(":
                self.next()
                args = []
                if not self.accept(")"):
                    while True:
                        args.append(self.expr_no_comma())
                        if self.accept(")"):
                            break
                        self.expect(",")
                return N("call", name=tok.text, args=args)
            return N("id", name=tok.text)
        raise SyntaxError(f"unexpected {tok.text!r} near {self.context()}")


# ── printing ────────────────────────────────────────────────────────────

SWIZZLE = re.compile(r"^[xyzw]+$|^[rgba]+$|^[stpq]+$")
RGBA_TO_XYZW = str.maketrans("rgbastpq", "xyzwxyzw")


class Emitter:
    def __init__(self, items, uniforms):
        self.items = items
        self.uniforms = uniforms  # name -> glsl type
        self.globals = {}  # glsl name -> wgsl name
        self.scopes = []
        self.needs_ratio = False
        self.counter = 0
        self.types = {}
        self.const_types = {}
        self.fn_types = {}
        self.overloads = {}

    def fresh(self, base):
        self.counter += 1
        return f"{base}_{self.counter}"

    def local_name(self, name):
        out = name + "_" if (name in WGSL_RESERVED or name in self.globals.values()) else name
        if name in ("progress", "ratio") or name in self.uniforms:
            out = name + "_"
        return out

    def declare(self, name, ty=None):
        wgsl = self.local_name(name)
        self.scopes[-1][name] = wgsl
        self.types[wgsl] = ty
        return wgsl

    def step(self, target, op):
        """`x++` for an integer, `x += 1.0` for a float: WGSL only
        increments integers."""
        text = self.e(target)
        ty = self.types.get(text)
        if ty == "float":
            return f"{text} {'+' if op == '++' else '-'}= 1.0"
        return f"{text}{op}"

    def resolve(self, name):
        for scope in reversed(self.scopes):
            if name in scope:
                return scope[name]
        if name in self.globals:
            return self.globals[name]
        if name == "progress":
            return "frame.progress"
        if name == "ratio":
            self.needs_ratio = True
            return "g_ratio()"
        if name in self.uniforms:
            ty = self.uniforms[name]
            return uniform_read(name, ty)
        if name in ("PI",):
            return "g_PI"
        raise NameError(f"unknown name {name!r}")

    # ── expressions

    def e(self, n):
        k = n.kind
        if k == "num":
            text = n.text.rstrip("fF")
            if text.endswith("."):
                text += "0"
            if text.startswith("."):
                text = "0" + text
            return text
        if k == "bool":
            return n.text
        if k == "paren":
            return f"({self.e(n.a)})"
        if k == "id":
            return self.resolve(n.name)
        if k == "un":
            return f"{n.op}{self.e(n.a)}" if n.op != "+" else self.e(n.a)
        if k == "bin":
            if n.op == "^^":
                return f"({self.e(n.a)} != {self.e(n.b)})"
            if n.op == "%":
                raise SyntaxError("integer % is not ported")
            return f"{self.e(n.a)} {n.op} {self.e(n.b)}"
        if k == "ternary":
            return f"select({self.e(n.b)}, {self.e(n.a)}, {self.e(n.cond)})"
        if k == "member":
            base = self.e(n.a)
            name = n.name
            if SWIZZLE.match(name):
                name = name.translate(RGBA_TO_XYZW)
            return f"{base}.{name}"
        if k == "index":
            return f"{self.e(n.a)}[{self.e(n.i)}]"
        if k == "call":
            return self.call(n)
        if k in ("assign", "pre", "post", "seq"):
            raise SyntaxError(f"{k} inside an expression is not ported")
        raise SyntaxError(f"unknown node {k}")

    # ── types (GLSL names), as far as the port needs them

    def ty(self, n):
        k = n.kind
        if k == "num":
            return "float" if re.search(r"[.eE]", n.text) else "int"
        if k == "bool":
            return "bool"
        if k in ("paren", "un"):
            return self.ty(n.a)
        if k == "id":
            name = n.name
            for scope in reversed(self.scopes):
                if name in scope:
                    return self.types.get(scope[name])
            if name in self.const_types:
                return self.const_types[name]
            if name in ("progress", "ratio"):
                return "float"
            if name in self.uniforms:
                return {"vec4": "vec4", "vec3": "vec3"}.get(self.uniforms[name], self.uniforms[name])
            if name == "PI":
                return "float"
            return None
        if k == "member":
            base = self.ty(n.a)
            if base and SWIZZLE.match(n.name):
                size = len(n.name)
                scalar = "int" if base.startswith("ivec") else ("bool" if base.startswith("bvec") else "float")
                if size == 1:
                    return scalar
                prefix = {"float": "vec", "int": "ivec", "bool": "bvec"}[scalar]
                return f"{prefix}{size}"
            return None
        if k == "index":
            base = self.ty(n.a)
            if base and base.startswith("mat"):
                return "vec" + base[3]
            if base and base.startswith(("vec", "ivec", "bvec")):
                return {"v": "float", "i": "int", "b": "bool"}[base[0]]
            return None
        if k == "bin":
            if n.op in ("<", ">", "<=", ">=", "==", "!=", "&&", "||", "^^"):
                return "bool"
            a, b = self.ty(n.a), self.ty(n.b)
            if a and a.startswith("mat") and b and b.startswith("vec"):
                return b
            if b and b.startswith("mat") and a and a.startswith("vec"):
                return a
            for t in (a, b):
                if t and (t.startswith("vec") or t.startswith("ivec") or t.startswith("mat")):
                    return t
            return a or b
        if k == "ternary":
            return self.ty(n.a) or self.ty(n.b)
        if k == "call":
            name = n.name
            if name in TYPES:
                return name
            if name in ("getFromColor", "getToColor"):
                return "vec4"
            if name in ("length", "distance", "dot", "determinant"):
                return "float"
            if name in self.fn_types:
                return self.fn_types[name]
            if name == "cross":
                return "vec3"
            types = [self.ty(a) for a in n.args]
            for t in types:
                if t and t.startswith(("vec", "ivec")):
                    return t
            return types[0] if types else None
        return None

    def splat(self, text, ty, want):
        """`text` (of GLSL type `ty`) as `want` when a scalar meets a vector."""
        if want and ty in ("float", "int", None) and want.startswith("vec"):
            if ty == "float" or ty is None or ty == "int":
                return f"{TYPES[want]}({text})"
        return text

    def call(self, n):
        name = n.name
        args = [self.e(a) for a in n.args]
        types = [self.ty(a) for a in n.args]
        vector = next((t for t in types if t and t.startswith("vec")), None)
        if name in ("clamp", "min", "max", "step", "smoothstep") and vector:
            args = [self.splat(a, t, vector) if not (t and t.startswith("vec")) else a for a, t in zip(args, types)]
        if name == "getFromColor":
            return f"g_from({args[0]})"
        if name == "getToColor":
            return f"g_to({args[0]})"
        if name in TYPES:
            ty = TYPES[name]
            if name.startswith("mat") and len(args) == 1:
                raise SyntaxError("mat(scalar) is not ported")
            return f"{ty}({', '.join(args)})"
        if name == "mod":
            # GLSL's mod, the remainder with the divisor's sign, for any mix of
            # scalars and vectors: WGSL's % truncates instead.
            a, b = args
            return f"(({a}) - ({b}) * floor(({a}) / ({b})))"
        if name == "atan" and len(args) == 2:
            return f"atan2({args[0]}, {args[1]})"
        if name in ("texture2D", "texture", "textureLod"):
            raise SyntaxError("texture reads are not ported")
        if name in ("lessThan", "greaterThan", "lessThanEqual", "greaterThanEqual", "equal", "notEqual"):
            op = {"lessThan": "<", "greaterThan": ">", "lessThanEqual": "<=", "greaterThanEqual": ">=", "equal": "==", "notEqual": "!="}[name]
            return f"({args[0]} {op} {args[1]})"
        if name in self.overloads:
            def fits(want, got):
                return got == want or (got in ("int", None) and want == "float")
            for params, mangled in self.overloads[name]:
                if len(params) == len(types) and all(fits(w, g) for w, g in zip(params, types)):
                    return f"{mangled}({', '.join(args)})"
            raise SyntaxError(f"no overload of {name} for {types}")
        if name in self.globals:
            return f"{self.globals[name]}({', '.join(args)})"
        return f"{FUNCS.get(name, name)}({', '.join(args)})"

    # ── statements

    def s(self, n, ind, out):
        pad = "    " * ind
        k = n.kind
        if k == "block":
            self.scopes.append({})
            for st in n.body:
                self.s(st, ind, out)
            self.scopes.pop()
        elif k == "decl":
            ty = TYPES[n.type]
            for name, value in n.decls:
                init = self.e(value) if value is not None else None
                wgsl = self.declare(name, n.type)
                if init is None:
                    out.append(f"{pad}var {wgsl}: {ty};")
                else:
                    out.append(f"{pad}var {wgsl}: {ty} = {init};")
        elif k == "expr":
            self.expr_stmt(n.value, pad, out)
        elif k == "if":
            out.append(f"{pad}if ({self.e(n.cond)}) {{")
            self.body(n.then, ind + 1, out)
            other = n.other
            while other is not None and other.kind == "if":
                out.append(f"{pad}}} else if ({self.e(other.cond)}) {{")
                self.body(other.then, ind + 1, out)
                other = other.other
            if other is not None:
                out.append(f"{pad}}} else {{")
                self.body(other, ind + 1, out)
            out.append(f"{pad}}}")
        elif k == "for":
            self.scopes.append({})
            init = ""
            if n.init is not None:
                if n.init.kind == "decl":
                    (name, value), = n.init.decls
                    v = self.e(value)
                    init = f"var {self.declare(name, n.init.type)}: {TYPES[n.init.type]} = {v}"
                else:
                    init = self.inline_stmt(n.init.value)
            cond = self.e(n.cond) if n.cond is not None else ""
            step = self.inline_stmt(n.step) if n.step is not None else ""
            out.append(f"{pad}for ({init}; {cond}; {step}) {{")
            self.body(n.body, ind + 1, out)
            out.append(f"{pad}}}")
            self.scopes.pop()
        elif k == "while":
            out.append(f"{pad}while ({self.e(n.cond)}) {{")
            self.body(n.body, ind + 1, out)
            out.append(f"{pad}}}")
        elif k == "return":
            out.append(f"{pad}return {self.e(n.value)};" if n.value is not None else f"{pad}return;")
        elif k in ("break", "continue"):
            out.append(f"{pad}{k};")
        else:
            raise SyntaxError(f"statement {k}")

    def body(self, n, ind, out):
        if n.kind == "block":
            self.s(n, ind, out)
        else:
            self.scopes.append({})
            self.s(n, ind, out)
            self.scopes.pop()

    def inline_stmt(self, n):
        """An assignment or increment for a `for` header."""
        if n.kind in ("pre", "post"):
            return self.step(n.a, n.op)
        if n.kind == "assign":
            if n.target.kind == "member" and len(n.target.name) > 1 and SWIZZLE.match(n.target.name):
                raise SyntaxError("swizzle assignment in a for header")
            return f"{self.e(n.target)} {n.op} {self.e(n.value)}"
        if n.kind == "seq":
            raise SyntaxError("comma in a for header is not ported")
        raise SyntaxError(f"for step {n.kind}")

    def expr_stmt(self, n, pad, out):
        if n.kind == "seq":
            for item in n.items:
                self.expr_stmt(item, pad, out)
            return
        if n.kind in ("pre", "post"):
            out.append(f"{pad}{self.step(n.a, n.op)};")
            return
        if n.kind == "assign":
            t = n.target
            if t.kind == "member" and len(t.name) > 1 and SWIZZLE.match(t.name):
                comps = t.name.translate(RGBA_TO_XYZW)
                base = self.e(t.a)
                value = self.e(n.value)
                tmp = self.fresh("sw")
                if n.op == "=":
                    out.append(f"{pad}let {tmp} = {value};")
                else:
                    out.append(f"{pad}let {tmp} = {base}.{comps} {n.op[:-1]} ({value});")
                for j, c in enumerate(comps):
                    out.append(f"{pad}{base}.{c} = {tmp}.{'xyzw'[j]};")
                return
            out.append(f"{pad}{self.e(t)} {n.op} {self.e(n.value)};")
            return
        if n.kind == "call":
            out.append(f"{pad}_ = {self.e(n)};")
            return
        raise SyntaxError(f"expression statement {n.kind}")

    # ── module

    def module(self):
        lines = []
        # names first, so a function may call one defined after it
        counts = {}
        for item in self.items:
            if item.kind == "fn":
                counts[item.name] = counts.get(item.name, 0) + 1
        for item in self.items:
            if item.kind in ("fn", "const"):
                if item.kind == "fn" and item.name == "transition":
                    continue
                self.globals[item.name] = "g_" + item.name
                if item.kind == "fn":
                    self.fn_types[item.name] = item.ret
                    if counts[item.name] > 1:
                        # GLSL overloads by argument types; WGSL does not:
                        # each overload gets a name of its own, and a call
                        # picks one by its arguments' types (see `call`).
                        mangled = "g_" + item.name + "_" + "_".join(t for t, _ in item.params)
                        item.wgsl_name = mangled
                        self.overloads.setdefault(item.name, []).append(([t for t, _ in item.params], mangled))
                elif item.type:
                    self.const_types[item.name] = item.type
        for item in self.items:
            if item.kind == "const":
                self.scopes = [{}]
                value = self.e(item.value)
                ty = f": {TYPES[item.type]}" if item.type else ""
                lines.append(f"const {self.globals[item.name]}{ty} = {value};")
            elif item.kind == "fn":
                self.scopes = [{}]
                ret = TYPES[item.ret]
                is_entry = item.name == "transition"
                names = []
                body = []
                for ty, pname in item.params:
                    if is_entry:
                        wgsl = self.declare(pname, ty)
                        names.append(f"uv_in: {TYPES[ty]}")
                        body.append(f"    var {wgsl}: {TYPES[ty]} = vec2<f32>(uv_in.x, 1.0 - uv_in.y);")
                    else:
                        wgsl = self.declare(pname, ty)
                        names.append(f"{wgsl}_in: {TYPES[ty]}")
                        body.append(f"    var {wgsl}: {TYPES[ty]} = {wgsl}_in;")
                self.s(item.body, 1, body)
                if is_entry:
                    sig = "fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32>"
                else:
                    arrow = f" -> {ret}" if ret else ""
                    fname = getattr(item, "wgsl_name", None) or self.globals[item.name]
                    sig = f"fn {fname}({', '.join(names)}){arrow}"
                lines.append(sig + " {")
                lines.extend(body)
                lines.append("}")
                lines.append("")
        return lines


RESERVED_KEYS = {"intensity": "power"}


def key_of(name):
    """A manifest key from a GLSL uniform name: lower snake case (the
    catalogue's rule), and never a key the host reserves."""
    key = re.sub(r"([a-z0-9])([A-Z])", r"\1_\2", name)
    key = re.sub(r"([A-Z]+)([A-Z][a-z])", r"\1_\2", key).lower()
    key = re.sub(r"[^a-z0-9_]", "_", key)
    return RESERVED_KEYS.get(key, key)


def uniform_read(name, ty):
    name = key_of(name)
    f = f"params.{name}"
    if ty == "float":
        return f
    if ty == "int":
        return f"i32({f})"
    if ty == "bool":
        return f"({f} > 0.5)"
    if ty == "vec2":
        return f"vec2<f32>(params.{name}_x, params.{name}_y)"
    if ty == "ivec2":
        return f"vec2<i32>(i32(params.{name}_x), i32(params.{name}_y))"
    if ty == "vec3":
        return f"params.{name}.xyz"
    if ty == "vec4":
        return f
    raise SyntaxError(f"uniform type {ty}")


# ── knobs from the source's comments ────────────────────────────────────

DEFAULT = re.compile(r"uniform\s+(\w+)\s+(\w+)\s*(?:/\*\s*=\s*(.+?)\s*\*/\s*;|;\s*//\s*=\s*(.+?)\s*$)")


def humanize(name):
    words = re.sub(r"([a-z0-9])([A-Z])", r"\1 \2", name).replace("_", " ").split()
    return " ".join(words).capitalize()


def numbers(text):
    return [float(x) for x in re.findall(r"-?\d+\.?\d*(?:[eE][+-]?\d+)?", text)]


def knobs(src):
    """Each uniform: its type, default, range and label from the comments."""
    lines = src.splitlines()
    out = []
    for i, line in enumerate(lines):
        m = DEFAULT.match(line.strip())
        if not m:
            if line.strip().startswith("uniform"):
                raise SyntaxError(f"a uniform with no default: {line.strip()}")
            continue
        ty, name, d1, d2 = m.groups()
        default = d1 or d2
        label, lo, hi, color = None, None, None, False
        j = i - 1
        while j >= 0 and lines[j].strip().startswith("//"):
            c = lines[j].strip()[2:].strip()
            r = re.match(r"@range\(([^)]*)\)\s*(.*)", c)
            if r:
                bounds = [float(x) for x in r.group(1).split(",")]
                lo, hi = bounds[0], bounds[1]
                label = label or r.group(2)
            elif c.startswith("@color"):
                color = True
                label = label or c[len("@color"):].strip()
            elif c.startswith("@param"):
                label = label or c[len("@param"):].strip()
            j -= 1
        out.append(dict(type=ty, name=name, default=default, lo=lo, hi=hi, label=label or humanize(name), color=color))
    return out


def short_label(text, name):
    text = text.strip()
    if not text or len(text) > 28:
        return humanize(name)
    return text[0].upper() + text[1:]


def manifest_params(knob_list):
    """`[[param]]` tables and the `Params` struct's fields."""
    tables, fields = [], []
    for k in knob_list:
        ty, glsl_name = k["type"], k["name"]
        name = key_of(glsl_name)
        label = short_label(k["label"], glsl_name)
        vals = numbers(k["default"])
        if ty in ("float", "int"):
            d = vals[0]
            lo, hi = k["lo"], k["hi"]
            if lo is None:
                lo, hi = (0.0, max(1.0, 2.0 * d)) if d >= 0 else (2.0 * d, -2.0 * d)
            step = 1 if ty == "int" else round((hi - lo) / 100.0, 6) or 0.01
            tables.append(dict(key=name, label=label, type="int" if ty == "int" else "float", min=lo, max=hi, default=d, step=step))
            fields.append(f"{name}: f32")
        elif ty == "bool":
            d = 1.0 if "true" in k["default"] else 0.0
            tables.append(dict(key=name, label=label, type="bool", min=0, max=1, default=d))
            fields.append(f"{name}: f32")
        elif ty in ("vec2", "ivec2"):
            if len(vals) == 1:
                vals = vals * 2
            for axis, v in zip("xy", vals):
                lo, hi = k["lo"], k["hi"]
                if lo is None:
                    m = max(1.0, abs(v) * 2.0)
                    lo, hi = (-m, m)
                kind = "int" if ty == "ivec2" else "float"
                tables.append(dict(key=f"{name}_{axis}", label=f"{label} {axis.upper()}", type=kind, min=lo, max=hi, default=v, step=1 if kind == "int" else round((hi - lo) / 100.0, 6)))
                fields.append(f"{name}_{axis}: f32")
        elif ty in ("vec3", "vec4"):
            if len(vals) == 1:
                vals = vals * (3 if ty == "vec3" else 4)
            if ty == "vec3":
                vals = vals + [1.0]
            packed = 0
            for v in vals[:4]:
                packed = (packed << 8) | max(0, min(255, round(v * 255)))
            tables.append(dict(key=name, label=label, type="color", min=0, max=4294967295, default=packed))
            fields.append(f"{name}: vec4<f32>")
        else:
            raise SyntaxError(f"uniform type {ty}")
    return tables, fields


# ── the package ─────────────────────────────────────────────────────────

PRELUDE = """
// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}
"""


def header(src):
    meta = {}
    for line in src.splitlines():
        m = re.match(r"\s*//\s*(Author|License|Description|Tags)\s*:\s*(.*)", line)
        if m and m.group(1) not in meta:
            meta[m.group(1)] = m.group(2).strip()
    return meta


def toml_value(v):
    if isinstance(v, str):
        return json.dumps(v, ensure_ascii=False)
    if isinstance(v, float):
        return repr(float(round(v, 6)))
    return str(v)


def port(src_path, entry, commit):
    src = src_path.read_text(encoding="utf-8")
    meta = header(src)
    if meta.get("License", "").upper() != "MIT":
        raise SyntaxError(f"licence is {meta.get('License')!r}, not MIT")
    knob_list = knobs(src)
    items = Parser(tokenize(src)).unit()
    uniforms = {k["name"]: k["type"] for k in knob_list}
    em = Emitter(items, uniforms)
    body = em.module()
    tables, fields = manifest_params(knob_list)
    struct = "struct Params { " + ", ".join(fields) + " }" if fields else "struct Params { unused: f32 }"
    text = "\n".join(body)
    # vector mod gets the vector helper
    wgsl = [
        f"// {entry['name']}: ported from gl-transitions `{src_path.name}`",
        f"// (https://github.com/gl-transitions/gl-transitions, commit {commit}).",
        f"// Original author: {meta.get('Author', 'unknown')}. Licence: MIT; see THIRD_PARTY_NOTICES.",
        f"// {meta.get('Description', '')}",
        "// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,",
        "// the original MIT.",
        struct,
        PRELUDE,
    ]
    if em.needs_ratio:
        wgsl.append("fn g_ratio() -> f32 {\n    return frame.size.x / max(frame.size.y, 1.0);\n}\n")
    wgsl.append("const g_PI: f32 = 3.141592653589793;\n" if "g_PI" in text and "const g_PI" not in text else "")
    wgsl.append(text)
    toml = [
        "format = 2",
        "",
        f"# {entry['name']}, ported from gl-transitions ({src_path.name}) by tools/port.py.",
        f"# Original author: {meta.get('Author', 'unknown')}; licence MIT.",
        "",
        "[effect]",
        f"id = {toml_value(entry['id'])}",
        f"name = {toml_value(entry['name'])}",
        "version = 1",
        'kind = "transition"',
        f"category = {toml_value(entry['category'])}",
        f"order = {entry['order']}",
        f"description = {toml_value(entry.get('description') or meta.get('Description', entry['name']))}",
    ]
    if not uses_param_struct(fields):
        pass
    for t in tables:
        toml.append("")
        toml.append("[[param]]")
        for key in ("key", "label", "type", "min", "max", "default", "step"):
            if key in t:
                toml.append(f"{key} = {toml_value(t[key])}")
    toml += [
        "",
        "[transition]",
        'entry = "effect.wgsl"',
        f"xfade = {toml_value(entry['xfade'])}",
        'fallback = "cross-fade"',
        "",
    ]
    fixtures = [
        "# The ends of the cut: nothing of the incoming picture before it starts,",
        "# nothing of the outgoing one after it ends.",
        "",
        "[[probe]]",
        'name = "start"',
        "input = [0.8, 0.5, 0.3, 1.0]",
        "to = [0.05, 0.15, 0.4, 1.0]",
        "progress = 0.0",
        "expect = [0.8, 0.5, 0.3, 1.0]",
        "",
        "[[probe]]",
        'name = "end"',
        "input = [0.8, 0.5, 0.3, 1.0]",
        "to = [0.05, 0.15, 0.4, 1.0]",
        "progress = 1.0",
        "expect = [0.05, 0.15, 0.4, 1.0]",
        "",
    ]
    return "\n".join(wgsl), "\n".join(toml), "\n".join(fixtures), meta


def uses_param_struct(fields):
    return bool(fields)


def main():
    src_dir, out_dir, list_path = map(Path, sys.argv[1:4])
    commit = sys.argv[4] if len(sys.argv) > 4 else "unknown"
    try:
        import tomllib
    except ModuleNotFoundError:  # Python < 3.11
        import tomli as tomllib

    listing = tomllib.loads(list_path.read_text(encoding="utf-8"))
    report = []
    ported = []
    for entry in listing["transition"]:
        src = src_dir / f"{entry['source']}.glsl"
        try:
            wgsl, toml, fixtures, meta = port(src, entry, commit)
        except Exception as error:  # noqa: BLE001 - reported, not fatal
            report.append(f"SKIP {entry['source']}: {error}")
            continue
        folder = out_dir / entry["id"]
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "effect.wgsl").write_text(wgsl, encoding="utf-8", newline="\n")
        (folder / "effect.toml").write_text(toml, encoding="utf-8", newline="\n")
        (folder / "fixtures.toml").write_text(fixtures, encoding="utf-8", newline="\n")
        report.append(f"OK   {entry['source']} -> {entry['id']} ({meta.get('Author')})")
        ported.append((entry, meta))
    print("\n".join(report))
    write_registry(out_dir.parent / "src" / "registry.rs", ported, commit)
    write_notice(out_dir.parent / "NOTICE.md", ported, commit, src_dir)


def rust_str(text):
    return json.dumps(text, ensure_ascii=False)


def write_registry(path, ported, commit):
    lines = [
        "// Generated by tools/port.py from transitions.toml; do not edit by hand.",
        "",
        "use crate::Ported;",
        "",
        "/// The gl-transitions commit the ports were made from.",
        f"pub const SOURCE_COMMIT: &str = {rust_str(commit)};",
        "",
        "/// Every ported transition, in the panel's order.",
        "pub const PORTED: &[Ported] = &[",
    ]
    for entry, meta in ported:
        lines += [
            "    Ported {",
            f"        id: {rust_str(entry['id'])},",
            f"        name: {rust_str(entry['name'])},",
            f"        category: {rust_str(entry['category'])},",
            f"        source: {rust_str(entry['source'] + '.glsl')},",
            f"        author: {rust_str(meta.get('Author', 'unknown'))},",
            f"        licence: {rust_str(meta.get('License', ''))},",
            f"        xfade: {rust_str(entry['xfade'])},",
            "    },",
        ]
    lines += ["];", ""]
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("\n".join(lines), encoding="utf-8", newline="\n")


def write_notice(path, ported, commit, src_dir):
    licence = (src_dir.parent / "LICENSE").read_text(encoding="utf-8").strip()
    lines = [
        "# gl-transitions (ported transitions)",
        "",
        "The transitions in `packages/capcraft.gl-*` are WGSL ports of shaders from",
        f"gl-transitions (https://github.com/gl-transitions/gl-transitions), commit `{commit}`.",
        "Each original file carries `License: MIT` in its header; the collection's licence follows.",
        "",
        "| Package | Original file | Author |",
        "|---|---|---|",
    ]
    for entry, meta in ported:
        lines.append(f"| `{entry['id']}` | `{entry['source']}.glsl` | {meta.get('Author', 'unknown')} |")
    lines += ["", "```", licence, "```", ""]
    path.write_text("\n".join(lines), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
