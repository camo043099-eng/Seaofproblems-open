# Genera los diccionarios de pronunciación china (assets/pron/*.txt) a partir de Unihan, CC-CEDICT y rime-cantonese.
# Uso: python gen_pron.py <carpeta con Unihan_Readings.txt, cedict, chars.yaml, jyut6ping3.words.dict.yaml> <salida>
import sys, re, os
src, out = sys.argv[1], sys.argv[2]
os.makedirs(out, exist_ok=True)
TONOS = {'a':'āáǎà','e':'ēéěè','i':'īíǐì','o':'ōóǒò','u':'ūúǔù','ü':'ǖǘǚǜ'}
def marcar(sil):
    m = re.match(r'^([a-zü:]+?)([1-5])$', sil.replace('u:', 'ü').replace('v', 'ü'))
    if not m: return sil
    s, t = m.group(1), int(m.group(2))
    if t == 5: return s
    for pref in ('a', 'e'):
        if pref in s: return s.replace(pref, TONOS[pref][t-1], 1)
    if 'ou' in s: return s.replace('o', TONOS['o'][t-1], 1)
    for i in range(len(s)-1, -1, -1):
        if s[i] in TONOS: return s[:i] + TONOS[s[i]][t-1] + s[i+1:]
    return s
def esHan(w): return all('\u4e00' <= c <= '\u9fff' or '\u3400' <= c <= '\u4dbf' or ord(c) >= 0x20000 for c in w)
# --- Unihan: mandarín por carácter
man = {}
pinlu = {}
for l in open(os.path.join(src, 'Unihan_Readings.txt'), encoding='utf-8'):
    if l.startswith('#') or not l.strip(): continue
    cp, k, v = l.rstrip('\n').split('\t')
    c = chr(int(cp[2:], 16))
    if k == 'kHanyuPinlu': pinlu[c] = re.sub(r'\(\d+\)', '', v.split()[0])
    elif k == 'kMandarin' and c not in man: man[c] = v.split()[0]
    elif k == 'kXHC1983' and c not in man: man[c] = v.split()[0].split(':')[1]
for c, v in pinlu.items(): man[c] = v
for c, v in {'長':'cháng','长':'cháng','了':'le','什':'shén','么':'me','麼':'me','著':'zhe','藏':'cáng','重':'zhòng','乐':'lè','樂':'lè','的':'de'}.items(): man[c] = v
# --- Cantonés por carácter (el de mayor %)
yue = {}
best = {}
first = {}
for l in open(os.path.join(src, 'chars.yaml'), encoding='utf-8'):
    if l.startswith('#') or '\t' not in l: continue
    p = l.rstrip('\n').split('\t')
    c, r = p[0], p[1]
    pct = float(p[2].rstrip('%')) if len(p) > 2 and p[2].rstrip('%').replace('.','').isdigit() else None
    if c not in first: first[c] = r
    if pct is not None and pct > best.get(c, (-1, ''))[0]: best[c] = (pct, r)
for c in first: yue[c] = best[c][1] if c in best else first[c]
# --- CEDICT: palabras cuya lectura difiere de la de sus caracteres sueltos
pal = {}
for l in open(os.path.join(src, 'cedict'), encoding='utf-8'):
    if l.startswith('#'): continue
    m = re.match(r'^(\S+) (\S+) \[([^\]]+)\]', l)
    if not m: continue
    trad, simp, py = m.groups()
    sils = [marcar(s.lower()) for s in py.split()]
    if len(sils) < 2 or len(sils) > 4: continue
    for w in {trad, simp}:
        if not esHan(w) or len(w) != len(sils) or w in pal: continue
        pal[w] = sils
dif = {}
for w, sils in pal.items():
    comp = [man.get(c) for c in w]
    norm = [re.sub(r'[āáǎà]', 'a', re.sub(r'[ēéěè]', 'e', s)) for s in sils]
    if any(c is None for c in comp) or [x for x in sils] != [x for x in comp]:
        # solo guarda si hay alguna diferencia real de lectura (tono o neutro) con la de los caracteres sueltos
        dif[w] = sils
with open(os.path.join(out, 'zh_c.txt'), 'w', encoding='utf-8', newline='\n') as f:
    for c in sorted(set(man) | set(yue)):
        f.write(f"{c}\t{man.get(c,'')}\t{yue.get(c,'')}\n")
with open(os.path.join(out, 'zh_w.txt'), 'w', encoding='utf-8', newline='\n') as f:
    for w, s in dif.items():
        # sin diferencias solo en tono neutro (cedict marca 5): se guarda igual, la lectura del diccionario manda
        f.write(f"{w}\t{' '.join(s)}\n")
# --- Cantonés: palabras cuya lectura difiere de la de sus caracteres
yw = {}
for l in open(os.path.join(src, 'jyut6ping3.words.dict.yaml'), encoding='utf-8'):
    if l.startswith('#') or '\t' not in l: continue
    p = l.rstrip('\n').split('\t')
    w, r = p[0], p[1].split()
    if len(w) < 2 or len(w) > 3 or len(w) != len(r) or not esHan(w) or w in yw: continue
    if [yue.get(c) for c in w] != r: yw[w] = r
with open(os.path.join(out, 'yue_w.txt'), 'w', encoding='utf-8', newline='\n') as f:
    for w, r in yw.items(): f.write(f"{w}\t{' '.join(r)}\n")
print(len(man), len(yue), len(dif), len(yw))
