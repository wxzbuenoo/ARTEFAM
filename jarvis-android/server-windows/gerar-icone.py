#!/usr/bin/env python3
"""Gera jarvis-icone.ico (reator ARC) multi-tamanho + .ico.b64.

O .b64 existe porque o push pro GitHub so aceita texto: o
criar-atalhos-jarvis.ps1 decodifica ele no notebook se o .ico
nao estiver junto. Rode: python3 gerar-icone.py
"""
import base64
import math
import os

from PIL import Image, ImageDraw, ImageFilter

S = 1024
C = S // 2


def desenhar():
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    # Fundo: quadrado arredondado azul-noite com leve gradiente radial.
    fundo = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    fd = ImageDraw.Draw(fundo)
    for r in range(720, 0, -8):
        t = r / 720
        cor = (int(6 + 14 * (1 - t)), int(16 + 30 * (1 - t)), int(38 + 52 * (1 - t)), 255)
        fd.ellipse([C - r, C - r, C + r, C + r], fill=cor)
    mascara = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mascara).rounded_rectangle([8, 8, S - 8, S - 8], radius=210, fill=255)
    img.paste(fundo, (0, 0), mascara)
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([8, 8, S - 8, S - 8], radius=210, outline=(64, 170, 255, 160), width=6)

    ciano = (110, 220, 255, 255)
    ciano_forte = (190, 245, 255, 255)
    azul = (40, 140, 255, 255)

    def anel(raio, largura, cor):
        d.ellipse([C - raio, C - raio, C + raio, C + raio], outline=cor, width=largura)

    # Aneis externos do reator.
    anel(408, 26, azul)
    anel(372, 10, ciano)
    # Segmentos (bobinas) ao redor.
    for i in range(10):
        a0 = i * 36 + 4
        d.arc([C - 330, C - 330, C + 330, C + 330], start=a0, end=a0 + 26,
              fill=ciano, width=44)
    anel(272, 14, ciano)
    # Triangulo central (nucleo do reator do filme).
    pts = []
    for ang in (-90, 150, 30):
        rad = math.radians(ang)
        pts.append((C + 205 * math.cos(rad), C + 205 * math.sin(rad)))
    d.polygon(pts, fill=(215, 248, 255, 255))
    d.line(pts + [pts[0]], fill=ciano_forte, width=18, joint="curve")
    # Nucleo brilhante.
    d.ellipse([C - 62, C - 62, C + 62, C + 62], fill=(255, 255, 255, 255))

    # Brilho: copia borrada por cima, so nas partes claras.
    brilho = img.filter(ImageFilter.GaussianBlur(26))
    img = Image.alpha_composite(brilho, img)
    return img


def main():
    aqui = os.path.dirname(os.path.abspath(__file__))
    # 256 cores: visual igual no icone, arquivo bem mais leve.
    img = desenhar().quantize(colors=256, method=Image.FASTOCTREE).convert("RGBA")
    tamanhos = [16, 24, 32, 48, 64, 128, 256]
    ico = os.path.join(aqui, "jarvis-icone.ico")
    # Cada tamanho redimensionado de verdade (ico leve, ~30 KB).
    imgs = [img.resize((t, t), Image.LANCZOS) for t in tamanhos]
    imgs[-1].save(ico, format="ICO", sizes=[(t, t) for t in tamanhos],
                  append_images=imgs[:-1])
    with open(ico, "rb") as f:
        dados = f.read()
    with open(ico + ".b64", "w", encoding="ascii") as f:
        f.write(base64.encodebytes(dados).decode("ascii"))
    img.resize((256, 256), Image.LANCZOS).save(os.path.join(aqui, "jarvis-icone-previa.png"))
    print("ico:", len(dados), "bytes")


if __name__ == "__main__":
    main()
