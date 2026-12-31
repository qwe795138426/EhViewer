"""Offline presentation contracts. No SDK, app data or network needed."""
from math import hypot
from pathlib import Path
from xml.etree import ElementTree as ET

RES = Path(__file__).resolve().parents[2] / 'app/src/main/res'
A = '{http://schemas.android.com/apk/res/android}'
APP = '{http://schemas.android.com/apk/res-auto}'


def xml(name):
    return ET.parse(RES / (name + '.xml')).getroot()


def view(layout, name):
    return xml('layout/' + layout).find(f".//*[@{A}id='@+id/{name}']")


def resources(file):
    return {c.get('name'): c.text for c in xml(file)}


def contrast(ink, paper):
    def lum(color):
        channels = bytes.fromhex(color[1:])
        assert len(channels) == 3
        return sum(weight * (v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4)
                   for weight, v in zip((.2126, .7152, .0722), (n / 255 for n in channels)))
    a, b = sorted(map(lum, (ink, paper)))
    return (b + .05) / (a + .05)


styles = {s.get('name'): {i.get('name'): i.text for i in s}
          for s in xml('values/styles').findall('style')}
for style in ('CardView.Search', 'CardView.Reactive'):
    assert styles[style].get('strokeWidth') == '0dp', style
assert xml('drawable/browse_field').find('stroke') is None
for layout in ('item_gallery_list', 'item_gallery_grid', 'item_download'):
    card = xml('layout/' + layout)
    assert card.get('style') == '@style/CardView.Reactive'
    assert all(card.get(A + key) == 'true' for key in ('clickable', 'checkable', 'focusable'))
    assert view(layout, 'thumb').get(APP + 'shapeAppearanceOverlay') == '@style/GalleryCoverShape'
for folder in ('layout', 'layout-w600dp'):
    header = xml(folder + '/gallery_detail_header')
    assert header.find(f".//*[@{A}id='@+id/thumb']").get(APP + 'shapeAppearanceOverlay') == '@style/GalleryCoverShape'
    assert [node.get('layout') for node in header.iter('include')] == [
        '@layout/gallery_detail_credits', '@layout/gallery_detail_info', '@layout/gallery_detail_primary']
assert xml('layout/item_history').find('include').get('layout') == '@layout/item_gallery_list'
assert view('item_gallery_preview', 'image').get(APP + 'shapeAppearanceOverlay') == '@style/GalleryCoverShape'

# The progress bar is a sibling overlay, outside the thumbnail's image mask.
# Check its two lower corners after dp rounding, not only the View bounds.
dimens = resources('values/dimens')
def size(value):
    if value.startswith('@dimen/'):
        value = dimens[value.split('/')[1]]
    return int(value.removesuffix('dp'))

radius = size(styles['GalleryCoverShape']['cornerSize'])
assert radius == size((styles['CardView.Normal'] | styles['CardView.Reactive'])['cardCornerRadius'])
progress = view('reading_mark', 'gallery_reading_progress')
assert progress.get(A + 'layout_gravity') == 'bottom' and progress.get(A + 'layout_width') == 'match_parent'
left, right, height = (size(progress.get(A + k)) for k in ('paddingLeft', 'paddingRight', 'layout_height'))
bottom = size(progress.get(A + 'layout_marginBottom', '0dp'))
language = size(view('reading_mark', 'simple_language').get(A + 'layout_marginBottom'))
assert left == right and height == 3
for dpi in range(120, 641):
    scale = dpi / 160
    def px(dp):
        return int(dp * scale + .5)
    for r in (radius * scale, px(radius)):
        assert hypot(max(0, r - px(left)), max(0, r - px(bottom))) <= r, (dpi, r, left, bottom)
    assert px(bottom) + px(height) < px(language)
    assert px(70) - 2 * px(left) >= px(50)  # retain useful width on the smallest list cover
print(f'PASS: {radius}dp covers, progress inside both curves and below language at 120..640dpi')
for name in ('start', 'stop', 'move'):
    icon = view('item_download', name)
    assert icon.get(A + 'layout_height') == icon.get(A + 'layout_width') == '48dp'
    assert icon.get(A + 'contentDescription') and icon.get(A + 'focusable') == 'true'
assert view('gallery_detail_credits', 'category').get(A + 'minHeight') == '48dp'
assert view('browse_sources', 'source_scroll').get(A + 'fillViewport') == 'true'
assert xml('drawable/feed_tab').find(f".//*[@{A}state_selected='true']") is not None
print('PASS: borderless surfaces, shared covers, selectable rows and action targets')

base = resources('values/colors')
night = base | resources('values-night/colors')
for mode, colors, paper, field, selected, suffix in (
    ('day', base, base['colorBackground'], base['gallery_field'], base['action_tone'], ''),
    ('night', night, night['colorBackground'], night['gallery_field'], night['action_tone'], ''),
    ('black', night, '#000000', base['gallery_field_black'], base['content_activated_black'], '_black'),
):
    selector = xml('color/content_reactive' + suffix)
    assert selector[-1].get(A + 'color') == ('@android:color/black' if suffix else '@color/colorBackground')
    for state in ('checked', 'activated'):
        assert selector.find(f"item[@{A}state_{state}='true']").get(A + 'color') == '@color/content_activated' + suffix
    for name in ('gallery_title', 'gallery_meta' + suffix, 'gallery_category' + suffix, 'action_ink'):
        minimum = min(contrast(colors[name], bg) for bg in (paper, field, selected))
        assert minimum >= 4.5, (mode, name, minimum)
        print(f'PASS: {mode} {name} >= {minimum:.2f}:1 on canvas, field and selection')

for width in (320, 360, 600, 840, 1200):
    dim = resources('values/dimens')
    for breakpoint in (600, 840, 1200):
        if width >= breakpoint:
            dim.update(resources(f'values-w{breakpoint}dp/dimens'))
    def dp(name):
        return int(dim[name].removesuffix('dp'))
    content = width - 2 * (dp('detail_side_inset') + 16)
    assert 288 <= content <= 840
    if width >= 600:
        assert content - dp('gallery_detail_thumb_width') - 24 >= 320
    else:
        assert content - dp('gallery_detail_thumb_width') - 16 >= 168
    assert dp('gallery_detail_thumb_width') * 3 == dp('gallery_detail_thumb_height') * 2
    print(f'PASS: {width}dp detail content {content}dp, cover {dp("gallery_detail_thumb_width")}dp')
