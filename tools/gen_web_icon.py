from PIL import Image, ImageDraw

S = 512
img = Image.new('RGBA', (S, S), (0, 0, 0, 0))
grad = Image.new('RGBA', (S, S))
d = ImageDraw.Draw(grad)
c1, c2 = (76, 155, 255), (123, 224, 255)
for y in range(S):
    t = y / (S - 1)
    r = int(c1[0] + (c2[0] - c1[0]) * t)
    g = int(c1[1] + (c2[1] - c1[1]) * t)
    b = int(c1[2] + (c2[2] - c1[2]) * t)
    d.line([(0, y), (S, y)], fill=(r, g, b, 255))

mask = Image.new('L', (S, S), 0)
ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=112, fill=255)
img.paste(grad, (0, 0), mask)

dr = ImageDraw.Draw(img)
white = (255, 255, 255, 235)
dr.rounded_rectangle([96, 244, 416, 336], radius=34, fill=white)
dr.rounded_rectangle([160, 196, 352, 268], radius=30, fill=white)
dr.ellipse([136, 312, 208, 384], fill=white)
dr.ellipse([304, 312, 376, 384], fill=white)
# windows: punch back to the gradient
win = Image.new('RGBA', (S, S), (0, 0, 0, 0))
wd = ImageDraw.Draw(win)
wd.rounded_rectangle([184, 212, 248, 252], radius=10, fill=(255, 255, 255, 255))
wd.rounded_rectangle([264, 212, 328, 252], radius=10, fill=(255, 255, 255, 255))
img.paste(grad, (0, 0), win)

from pathlib import Path
img.save(Path(__file__).resolve().parent.parent / 'apps/xingrui-manager/src/main/res/raw/web_icon.png')
print('icon saved', img.size)
