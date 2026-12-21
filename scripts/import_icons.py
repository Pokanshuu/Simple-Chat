"""Convert the SimpleCat and Lucide 24px SVG sources into Android drawables."""
from pathlib import Path
from xml.etree import ElementTree as ET
from xml.sax.saxutils import quoteattr
import sys

ROOT = Path(__file__).resolve().parents[1]
ART = ROOT / 'artwork'
RES = ROOT / 'android-app/src/main/res'


def geometry(node):
    shape = node.tag.rsplit('}', 1)[-1]
    if shape == 'path':
        return node.attrib['d']
    if shape == 'circle':
        x, y, r = (float(node.attrib[k]) for k in ('cx', 'cy', 'r'))
        return f'M{x-r:g},{y:g}a{r:g},{r:g} 0 1,0 {2*r:g},0a{r:g},{r:g} 0 1,0 {-2*r:g},0Z'
    raise ValueError(f'Unsupported SVG element {shape}')


def convert(svg, filled=False):
    tree = ET.parse(svg).getroot()
    if tree.get('viewBox') != '0 0 24 24' or tree.get('fill') != 'none' or tree.get('stroke') != 'currentColor':
        raise ValueError(f'Unexpected SVG attributes: {svg}')
    stroke = '@color/simple_brand_primary' if svg.name == 'simple-cat.svg' else '#FF000000'
    fill = ' android:fillColor="#FF000000"' if filled else ''
    paths = []
    for node in tree:
        if 'transform' in node.attrib or 'style' in node.attrib:
            raise ValueError(f'Unsupported transform/style: {svg}')
        paths.append(f'''    <path{fill} android:strokeColor="{stroke}" android:strokeWidth="{tree.attrib['stroke-width']}"
        android:strokeLineCap="{tree.attrib['stroke-linecap']}" android:strokeLineJoin="{tree.attrib['stroke-linejoin']}"
        android:pathData={quoteattr(geometry(node))} />''')
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated from {svg.relative_to(ROOT).as_posix()} by scripts/import_icons.py -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">
''' + '\n'.join(paths) + '\n</vector>\n'


def main(check):
    outputs = {RES/'raw/lucide_license.txt': (ART/'lucide/LICENSE-LUCIDE').read_bytes()}
    for svg in [ART/'simple-cat.svg', *sorted((ART/'lucide').glob('*.svg'))]:
        prefix = 'ic_lucide_' if svg.parent.name == 'lucide' else 'ic_'
        name = prefix + svg.stem.replace('-', '_') + '.xml'
        outputs[RES/'drawable'/name] = convert(svg).encode()
    outputs[RES/'drawable/ic_lucide_star_filled.xml'] = convert(ART/'lucide/star.svg', filled=True).encode()
    for path, data in outputs.items():
        if check:
            if not path.exists() or path.read_bytes().replace(b'\r\n',b'\n') != data.replace(b'\r\n',b'\n'):
                raise SystemExit(f'Stale resource: {path}')
        else:
            path.parent.mkdir(parents=True,exist_ok=True)
            path.write_bytes(data)
    print(f'{len(outputs)-1} vector resources and Lucide license verified' if check else 'Generated Android resources')


if __name__ == '__main__':
    main('--check' in sys.argv)
