#!/usr/bin/env python3
"""Generate the world phone-number format tables used by both engines.

Usage:
    python3 tools/gen_number_data.py [PhoneNumberMetadata.xml] [countries.csv]

Inputs are Google libphonenumber's `PhoneNumberMetadata.xml` and (optionally)
the ISO country-name CSV. The committed tables were generated from commit
`9c0e0539bbf0d8e698305a98cc3fe40ea597b8c9`:
https://raw.githubusercontent.com/google/libphonenumber/9c0e0539bbf0d8e698305a98cc3fe40ea597b8c9/resources/PhoneNumberMetadata.xml

Outputs:
    engine-rs/src/number_data.rs
    app/src/main/cpp/number_data.h

The generator picks the mobile national pattern for every territory (falling
back to fixed-line/general when mobile metadata is missing), compiles it to a
fixed-length expression using only digits, `.`, `[0-9-]` classes and `(a|b)`
alternatives, and validates generated samples against the original regex.
"""

import csv
import json
import random
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


# ---- regex parser / fixed-length compiler ----------------------------------

def parse_class(expr, i):
    i += 1
    neg = False
    if i < len(expr) and expr[i] == '^':
        neg = True
        i += 1
    mask = 0
    first = True
    while i < len(expr):
        c = expr[i]
        if c == ']' and not first:
            break
        first = False
        if c == '\\' and i + 1 < len(expr):
            n = expr[i + 1]
            if n == 'd':
                mask |= 0x3FF
                i += 2
                continue
            if n == 's':
                i += 2
                continue
            if n.isdigit():
                mask |= 1 << int(n)
                i += 2
                continue
            i += 2
            continue
        if i + 2 < len(expr) and expr[i + 1] == '-' and expr[i + 2] != ']':
            a, b = c, expr[i + 2]
            for d in range(int(a), int(b) + 1):
                mask |= 1 << d
            i += 3
            continue
        if c.isdigit():
            mask |= 1 << int(c)
        i += 1
    if neg:
        mask = 0x3FF & ~mask
    return mask, i + 1


class Parser:
    def __init__(self, expr, allowed_lengths):
        self.s = ''.join(expr.split())
        self.i = 0
        self.allowed = set(allowed_lengths)
        self.maxlen = max(allowed_lengths) if allowed_lengths else 15

    def peek(self):
        return self.s[self.i] if self.i < len(self.s) else ''

    def parse_alt(self):
        branches = [self.parse_seq()]
        while self.peek() == '|':
            self.i += 1
            branches.append(self.parse_seq())
        return ('alt', branches)

    def parse_seq(self):
        items = []
        while self.i < len(self.s) and self.s[self.i] not in '|)':
            atom = self.parse_atom()
            if atom is None:
                continue
            q = self.s[self.i] if self.i < len(self.s) else ''
            if q in '{?*+':
                self.i += 1
                if q == '{':
                    j = self.s.index('}', self.i)
                    spec = self.s[self.i:j]
                    self.i = j + 1
                    if ',' in spec:
                        lo, hi = spec.split(',')
                        lo = int(lo) if lo else 0
                        hi = int(hi) if hi else self.maxlen
                    else:
                        lo = hi = int(spec)
                elif q == '?':
                    lo, hi = 0, 1
                elif q == '*':
                    lo, hi = 0, self.maxlen
                else:
                    lo, hi = 1, self.maxlen
                if self.peek() == '?':
                    self.i += 1
                atom = ('rep', atom, lo, hi)
            items.append(atom)
        return ('seq', items)

    def parse_atom(self):
        c = self.peek()
        if c == '(':
            self.i += 1
            if self.s.startswith('?:', self.i):
                self.i += 2
            elif self.s.startswith('?', self.i):
                raise ValueError('group extension at ' + self.s[self.i:self.i + 20])
            inner = self.parse_alt()
            assert self.peek() == ')', (self.peek(), self.s[self.i:self.i + 30])
            self.i += 1
            return inner
        if c == '[':
            mask, self.i = parse_class(self.s, self.i)
            return ('set', mask)
        if c == '\\':
            n = self.s[self.i + 1]
            self.i += 2
            if n == 'd':
                return ('set', 0x3FF)
            if n.isdigit():
                return ('set', 1 << int(n))
            raise ValueError('escape \\' + n + ' in ' + self.s[:60])
        if c.isdigit():
            self.i += 1
            return ('set', 1 << int(c))
        raise ValueError('unexpected ' + repr(c) + ' in ' + self.s[self.i:self.i + 30])


# ---- AST helpers -----------------------------------------------------------

def possible_lens(node, maxlen=15, cache=None):
    k = node[0]
    if k == 'set':
        return {1}
    if k == 'seq':
        cur = {0}
        for it in node[1]:
            sub = possible_lens(it, maxlen)
            nxt = set()
            for a in cur:
                for b in sub:
                    if a + b <= maxlen:
                        nxt.add(a + b)
            cur = nxt
            if not cur:
                break
        return cur
    if k == 'alt':
        out = set()
        for br in node[1]:
            out |= possible_lens(br, maxlen)
        return out
    if k == 'rep':
        inner = possible_lens(node[1], maxlen)
        out = set()
        cur = {0}
        for count in range(1, node[3] + 1):
            nxt = set()
            for a in cur:
                for b in inner:
                    if a + b <= maxlen:
                        nxt.add(a + b)
            cur = nxt
            if count >= node[2]:
                out |= cur
            if not cur:
                break
        if node[2] == 0:
            out.add(0)
        return out
    raise ValueError(k)


def mask_to_class(mask):
    digits = [d for d in range(10) if (mask >> d) & 1]
    if len(digits) == 10:
        return '.'
    if len(digits) == 1:
        return str(digits[0])
    parts = []
    i = 0
    while i < len(digits):
        j = i
        while j + 1 < len(digits) and digits[j + 1] == digits[j] + 1:
            j += 1
        if j - i >= 2:
            parts.append(f'{digits[i]}-{digits[j]}')
        else:
            for d in digits[i:j + 1]:
                parts.append(str(d))
        i = j + 1
    return '[' + ''.join(parts) + ']'


def compile_len(node, target, memo=None):
    key = (id(node), target)
    if memo is not None and key in memo:
        return memo[key]
    k = node[0]
    out = []
    if k == 'set':
        if target == 1:
            out = [mask_to_class(node[1])]
    elif k == 'seq':
        cur = {0: ['']}
        for it in node[1]:
            sub_all = {}
            for length in possible_lens(it):
                if length > target:
                    continue
                exprs = compile_len(it, length, memo)
                if exprs:
                    sub_all[length] = exprs
            nxt = {}
            for l1, e1s in cur.items():
                for l2, e2s in sub_all.items():
                    length = l1 + l2
                    if length > target:
                        continue
                    bucket = nxt.setdefault(length, [])
                    for a in e1s:
                        for b in e2s:
                            if len(bucket) < 64:
                                bucket.append(a + b)
            cur = nxt
            if not cur:
                break
        out = cur.get(target, [])
    elif k == 'alt':
        seen = set()
        for br in node[1]:
            for e in compile_len(br, target, memo):
                if e not in seen:
                    seen.add(e)
                    out.append(e)
    elif k == 'rep':
        inner = node[1]
        lo, hi = node[2], node[3]
        ilens = sorted(length for length in possible_lens(inner) if length > 0)
        results = []

        def rec(rem_len, count_left_min, count_left_max, parts):
            if rem_len == 0:
                results.append(''.join(parts))
                return
            if count_left_max == 0:
                return
            for length in ilens:
                if length > rem_len:
                    break
                exprs = compile_len(inner, length, memo)
                for e in exprs:
                    parts.append(e)
                    rec(rem_len - length, max(0, count_left_min - 1),
                        count_left_max - 1, parts)
                    parts.pop()

        rec(target, lo, hi, [])
        seen = set()
        for e in results:
            if e not in seen:
                seen.add(e)
                out.append(e)
    seen = set()
    final = []
    for e in out:
        if e not in seen:
            seen.add(e)
            final.append(e)
    if len(final) > 128:
        final = final[:128]
    if memo is not None:
        memo[key] = final
    return final


def combine_alts(exprs):
    uniq = []
    seen = set()
    for e in exprs:
        if e not in seen:
            seen.add(e)
            uniq.append(e)
    if len(uniq) == 1:
        return uniq[0]
    return '(' + '|'.join(uniq) + ')'


def convert(node, allowed_lens):
    parts = []
    for length in sorted(allowed_lens):
        exprs = compile_len(node, length, {})
        if exprs:
            parts.append(combine_alts(exprs))
    if not parts:
        return None
    return '|'.join(parts) if len(parts) > 1 else parts[0]


# ---- sampling / validation -------------------------------------------------

def sample_expr(expr, rng):
    def parse(pos):
        def term(pos):
            c = expr[pos]
            if c == '(':
                pos += 1
                branches = []
                while True:
                    fn, pos = seq(pos)
                    branches.append(fn)
                    if expr[pos] == '|':
                        pos += 1
                        continue
                    assert expr[pos] == ')'
                    pos += 1
                    break
                return (lambda branches=branches: rng.choice(branches)()), pos
            if c == '.':
                return (lambda: str(rng.randrange(10))), pos + 1
            if c == '[':
                end = expr.index(']', pos)
                content = expr[pos + 1:end]
                digits = []
                i = 0
                while i < len(content):
                    if i + 2 < len(content) and content[i + 1] == '-':
                        for d in range(int(content[i]), int(content[i + 2]) + 1):
                            digits.append(str(d))
                        i += 3
                    else:
                        digits.append(content[i])
                        i += 1
                return (lambda digits=digits: rng.choice(digits)), end + 1
            assert c.isdigit(), (c, expr[pos:pos + 30])
            return (lambda c=c: c), pos + 1

        def seq(pos):
            fns = []
            while pos < len(expr) and expr[pos] not in ')|':
                fn, pos = term(pos)
                fns.append(fn)
            return (lambda fns=fns: ''.join(f() for f in fns)), pos

        fn, pos = seq(0)
        assert pos == len(expr), pos
        return fn

    return parse(0)()


def load_territories(metadata_path, csv_path):
    raw = metadata_path.read_text(encoding='utf-8')
    root = ET.fromstring(raw)
    names = {}
    for match in re.finditer(r'<!--\s*(.+?)\s*\(([A-Z0-9]{2})\)\s*-->', raw):
        names[match.group(2)] = match.group(1)
    csv_names = {}
    if csv_path and csv_path.exists():
        with csv_path.open(encoding='utf-8') as handle:
            for row in csv.DictReader(handle):
                csv_names[row['alpha-2']] = row['name']

    rows = []
    problems = []
    for territory in root.findall('territories/territory'):
        iso = territory.get('id')
        if iso == '001':
            continue
        dial = territory.get('countryCode')
        name = names.get(iso) or csv_names.get(iso) or iso
        chosen = None
        for typ in ('mobile', 'fixedLine', 'generalDesc'):
            element = territory.find(typ)
            if element is None:
                continue
            pattern = element.findtext('nationalNumberPattern')
            if not pattern or not pattern.strip():
                continue
            lengths = None
            possible = element.find('possibleLengths')
            if possible is not None and possible.get('national'):
                lengths = []
                spec = possible.get('national').replace('[', '').replace(']', '')
                for part in spec.split(','):
                    part = part.strip()
                    if '-' in part:
                        a, b = part.split('-')
                        lengths.extend(range(int(a), int(b) + 1))
                    elif part:
                        lengths.append(int(part))
            example = element.findtext('exampleNumber')
            chosen = (typ, pattern, lengths, example)
            break
        if not chosen:
            problems.append((iso, 'no pattern'))
            continue
        typ, pattern, lengths, example = chosen
        if not lengths:
            lengths = list(range(4, 16))
        target_len = len(example) if example else max(lengths)
        if target_len not in lengths:
            candidates = [length for length in lengths if 4 <= length <= 15]
            target_len = max(candidates) if candidates else None
        try:
            parser = Parser(pattern, [target_len])
            ast = parser.parse_alt()
            assert parser.i == len(parser.s)
            assert target_len in possible_lens(ast)
            expr = convert(ast, [target_len])
            if expr is None:
                raise ValueError('no expr')
        except Exception as exc:
            problems.append((iso, str(exc)[:100], pattern.strip()[:80]))
            continue
        if not example:
            example = '0' * target_len
        raw_pattern = ''.join(pattern.split())
        rows.append({
            'iso': iso, 'name': name, 'dial': dial, 'example': example,
            'expr': expr, 'len': target_len, 'type': typ, 'raw': raw_pattern,
        })

    if problems:
        print('skipped/problem territories:', len(problems), problems[:10])

    rng = random.Random(42)
    bad = []
    for row in rows:
        assert len(row['example']) == row['len'], row['iso']
        assert all(c in '0123456789.[\\]-|()' for c in row['expr']), row['iso']
        rx = re.compile('(?:' + row['raw'] + r')\Z')
        ok = 0
        for _ in range(30):
            sample = sample_expr(row['expr'], rng)
            if len(sample) == row['len'] and rx.fullmatch(sample):
                ok += 1
        if ok < 30:
            bad.append((row['iso'], ok))
    if bad:
        raise SystemExit(f'generated samples failed validation: {bad[:10]}')
    return sorted(rows, key=lambda row: row['iso'])


# ---- file writers ----------------------------------------------------------

def quote(value):
    return json.dumps(value, ensure_ascii=False)


def write_rust(rows, output):
    lines = [
        '//! Country calling formats generated from Google libphonenumber',
        '//! `PhoneNumberMetadata.xml` (245 territories, mobile patterns preferred,',
        '//! fixed-line fallback for territories without mobile metadata).',
        '//! Do not edit by hand; regenerate with tools/gen_number_data.py.',
        '',
        '#[derive(Clone, Copy, Debug)]',
        'pub struct Country {',
        "    pub iso: &'static str,",
        "    pub name: &'static str,",
        "    pub dial: &'static str,",
        "    pub pattern: &'static str,",
        '    pub length: usize,',
        "    pub example: &'static str,",
        '}',
        '',
        f'pub static COUNTRIES: [Country; {len(rows)}] = [',
    ]
    for row in rows:
        lines.append(
            '    Country { iso: %s, name: %s, dial: %s, pattern: %s, length: %d, example: %s },'
            % (quote(row['iso']), quote(row['name']), quote(row['dial']),
               quote(row['expr']), row['len'], quote(row['example']))
        )
    lines.append('];')
    lines.append('')
    output.write_text('\n'.join(lines), encoding='utf-8')


def write_cpp(rows, output):
    lines = [
        '// Generated from Google libphonenumber PhoneNumberMetadata.xml.',
        '// 245 territories, mobile patterns preferred (fixed-line fallback).',
        '#pragma once',
        '',
        'struct NumberCountry {',
        '    const char* iso;',
        '    const char* name;',
        '    const char* dial;',
        '    const char* pattern;',
        '    int length;',
        '    const char* example;',
        '};',
        '',
        'static const NumberCountry NUMBER_COUNTRIES[] = {',
    ]
    for row in rows:
        lines.append(
            '    {%s, %s, %s, %s, %d, %s},'
            % (quote(row['iso']), quote(row['name']), quote(row['dial']),
               quote(row['expr']), row['len'], quote(row['example']))
        )
    lines.append('};')
    lines.append(f'static const int NUMBER_COUNTRY_COUNT = {len(rows)};')
    lines.append('')
    output.write_text('\n'.join(lines), encoding='utf-8')


def main():
    root = Path(__file__).resolve().parent.parent
    metadata = Path(sys.argv[1]) if len(sys.argv) > 1 else root / 'PhoneNumberMetadata.xml'
    csv_path = Path(sys.argv[2]) if len(sys.argv) > 2 else root / 'countries.csv'
    rows = load_territories(metadata, csv_path)
    write_rust(rows, root / 'engine-rs/src/number_data.rs')
    write_cpp(rows, root / 'app/src/main/cpp/number_data.h')
    total = sum(len(row['expr']) for row in rows)
    print(f'generated {len(rows)} territories ({total} pattern chars)')


if __name__ == '__main__':
    main()
