from pathlib import Path
import xml.etree.ElementTree as ET

res = Path(__file__).resolve().parents[2] / 'app/src/main/res'
def tree(path): return ET.parse(res/path).getroot()
def styles(): return {s.attrib['name']:{x.attrib['name']:(x.text or '').strip() for x in s.findall('item')} for s in tree('values/themes.xml').findall('style')}
def colors(path): return {c.attrib['name']:(c.text or '').strip() for c in tree(path).findall('color')}
themes=styles(); base=colors('values/colors.xml'); dark=base|colors('values-night/colors.xml')
expected={'galleryMetaColor':('gallery_meta','gallery_meta_black'),'galleryCategoryColor':('gallery_category','gallery_category_black'),'gallerySurfaceEdgeColor':('surface_edge','gallery_surface_edge_black'),'galleryActionToneColor':('action_tone','gallery_action_tone_black')}
for attr,(ordinary,black) in expected.items():
 for theme in ('Base.AppTheme.Light','Base.AppTheme'):
  assert themes[theme][attr]=='@color/'+ordinary
 assert themes['ThemeOverlay.Black'][attr]=='@color/'+black
 assert black in base
print('PASS: light/dark retain existing color resources; black overlay resolves four scoped colors')
def rgb(s):
 s=s.removeprefix('#')
 if len(s)==8: s=s[2:]
 if len(s)==3: s=''.join(c*2 for c in s)
 return [int(s[i:i+2],16)/255 for i in (0,2,4)]
def lum(s): return sum(w*(v/12.92 if v<=.04045 else ((v+.055)/1.055)**2.4) for v,w in zip(rgb(s),(.2126,.7152,.0722)))
def contrast(a,b):
 x,y=sorted((lum(a),lum(b)),reverse=True)
 return (x+.05)/(y+.05)
for name in ('gallery_meta_black','gallery_category_black'):
 for back in ('#000000','#191919','#143633','#292929'):
  ratio=contrast(base[name],back)
  assert ratio >= 4.5,(name,back,ratio)
  print(f'PASS: {name} on {back}: {ratio:.2f}:1 (static calculation)')
ratio=contrast(dark['action_ink'],base['gallery_action_tone_black'])
assert ratio>=4.5
print(f'PASS: night action ink on black action tone: {ratio:.2f}:1 (static calculation)')
attrs={x.attrib['name'] for x in tree('values/attrs.xml').find("declare-styleable[@name='Theme']").findall('attr')}
assert set(expected)<=attrs
style=tree('values/styles.xml')
reactive=style.find("style[@name='CardView.Reactive']")
assert {i.attrib['name']:i.text for i in reactive.findall('item')}['strokeWidth']=='0dp'
print('PASS: attributes declared and reactive list remains borderless')
