# verify_exit_single_mode.py — v1.6.1 static guard.
# Run: python tests/verify_exit_single_mode.py
#
# Before the 2026-12-01 fix, opening a book via the system "Open with" dialog
# locked the app into single-file mode for the whole session: the 选目录 button
# refused to act, back had no library to return to, and the only exit was to
# kill the app. This guard fails if any of the escape hatches regresses:
#   * 选目录 in single-file mode calls exitSingleFileMode()
#   * exitSingleFileMode() rebuilds the SAF index from a persisted tree
#   * loadTree() tolerates a null safIndex by persisting a tree first
#   * the toast wording tells the user BOTH escape hatches, not just "exit"
import re
import os

ROOT = os.path.join(os.path.dirname(__file__), '..')
def R(p):
    with open(os.path.join(ROOT, p), 'r', encoding='utf-8') as f:
        return f.read()

src_main = R('src/song/tools/tfreader/MainActivity.java')
assert 'private Uri persistedTreeUri()' in src_main, 'persistedTreeUri() helper missing'
assert 'private void exitSingleFileMode()' in src_main, 'exitSingleFileMode() helper missing'
assert 'private void initSafIndexFrom(Uri tree)' in src_main, 'initSafIndexFrom() helper missing'
assert 'exitSingleFileMode()' in src_main, '选目录 button must call exitSingleFileMode() in single-file mode'
assert 'persistedTreeUri()' in src_main, 'loadTree must fall back to persistedTreeUri() when safIndex is null'

# The 选目录 click handler must route single-file mode to exit, not block.
m = re.search(r'if\s*\(\s*singleFileMode\s*\)\s*\{\s*exitSingleFileMode\(\)', src_main)
assert m, '选目录 click handler must call exitSingleFileMode() when singleFileMode is true'

# loadTree must survive a null safIndex by rebuilding from the persisted tree.
m = re.search(r'if\s*\(\s*safIndex\s*==\s*null\s*\)\s*\{[\s\S]*?persistedTreeUri\(\)', src_main)
assert m, 'loadTree() must fall back to persistedTreeUri() when safIndex is null'

# toast wording must mention both escape hatches (选目录 + 再开一本)
for lang in ['values', 'values-en', 'values-zh-rTW', 'values-zh-rCN']:
    text = R(f'res/{lang}/strings.xml')
    mm = re.search(r'name="toast_single_mode">([^<]+)<', text)
    assert mm, f'{lang}: toast_single_mode missing'
    val = mm.group(1)
    assert ('选目录' in val) or ('Choose folder' in val) or ('選目錄' in val), \
        f'{lang}: toast_single_mode must point at 选目录: {val!r}'
    assert ('再开一本' in val) or ('Open another' in val) or ('再開一本' in val), \
        f'{lang}: toast_single_mode must point at 再开一本: {val!r}'

print('PASS  Open-with exit path wired: 选目录 -> exitSingleFileMode -> persistedTreeUri; toast tells the user both exits')
