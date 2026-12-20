# Bundled Font Licenses (SIL Open Font License 1.1)

`Linkpoint-Android` bundles Latin-subsetted Open Font License (OFL) `.ttf` typefaces in `app/src/main/res/font/` so all canonical layout packs render their signature typography offline with zero network calls or font-swap flicker.

Proprietary OS typefaces (`SF Pro`, `Segoe UI`, `Helvetica Neue`, `Tahoma`, `Lucida Grande`, `Courier New`) are **never** bundled; packs referencing those stacks resolve to Android system fallbacks (`FontFamily.SansSerif` / `FontFamily.Monospace`), except `metro` which resolves to `Open Sans` from its canonical secondary stack.

## Bundled Typefaces

All font binaries were sourced from the official [`google/fonts`](https://github.com/google/fonts) repository, instanced to the required weight ranges, and subsetted to Latin + Latin-1 Supplement + Latin Extended-A + General Punctuation (`U+0020-007E, U+00A0-00FF, U+0100-017F, U+2000-206F, U+20AC, U+2122, U+2190-2193, U+25B2, U+25BC, U+25C0, U+25B6`) while preserving OpenType layout features (`kern`, `liga`, `calt`, `tnum`, `lnum`, `mark`, `mkmk`).

| Resource File | Typeface | Weights / Axes | License | Upstream Copyright Notice |
| --- | --- | --- | --- | --- |
| `res/font/antonio.ttf` | Antonio | Variable `wght` 400–700 | SIL OFL 1.1 | Copyright 2013 The Antonio Project Authors (https://github.com/googlefonts/antonioFont) |
| `res/font/nunito_sans.ttf` | Nunito Sans | Variable `wght` 400–700 | SIL OFL 1.1 | Copyright 2016 The Nunito Sans Project Authors (https://github.com/Fonthausen/NunitoSans) |
| `res/font/jost.ttf` | Jost | Variable `wght` 400–700 | SIL OFL 1.1 | Copyright 2020 The Jost Project Authors (https://github.com/indestructible-type) |
| `res/font/source_serif_4.ttf` | Source Serif 4 | Variable `wght` 400–700 | SIL OFL 1.1 | Copyright 2014 The Source Serif 4 Project Authors (https://github.com/adobe-fonts/source-serif) |
| `res/font/share_tech_mono.ttf` | Share Tech Mono | Static Regular 400 | SIL OFL 1.1 | Copyright (c) 2012, Carrois Type Design, Ralph du Carrois (post@carrois.com www.carrois.com), with Reserved Font Name 'Share' |
| `res/font/jetbrains_mono.ttf` | JetBrains Mono | Variable `wght` 400–700 | SIL OFL 1.1 | Copyright 2020 The JetBrains Mono Project Authors (https://github.com/JetBrains/JetBrainsMono) |
| `res/font/inter.ttf` | Inter | Variable `wght` 300–700 | SIL OFL 1.1 | Copyright 2020 The Inter Project Authors (https://github.com/rsms/inter) |
| `res/font/open_sans.ttf` | Open Sans | Variable `wght` 300–700 | SIL OFL 1.1 | Copyright 2020 The Open Sans Project Authors (https://github.com/googlefonts/opensans) |

## SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007

```text
PREAMBLE
The goals of the Open Font License (OFL) are to stimulate worldwide
development of collaborative font projects, to support the font creation
efforts of academic and linguistic communities, and to provide a free and
open framework in which fonts may be shared and improved in partnership
with others.

The OFL allows the licensed fonts to be used, studied, modified and
redistributed freely as long as they are not sold by themselves. The
fonts, including any derivative works, can be bundled, embedded,
redistributed and/or sold with any software provided that any reserved
names are not used by derivative works. The fonts and derivatives,
however, cannot be released under any other type of license. The
requirement for fonts to remain under this license does not apply
to any document created using the fonts or their derivatives.

DEFINITIONS
"Font Software" refers to the set of files released by the Copyright
Holder(s) under this license and clearly marked as such. This may
include source files, build scripts and documentation.

"Reserved Font Name" refers to any names specified as such after the
copyright statement(s).

"Original Version" refers to the collection of Font Software components as
distributed by the Copyright Holder(s).

"Modified Version" refers to any derivative made by adding to, deleting,
or substituting -- in part or in whole -- any of the components of the
Original Version, by changing formats or by porting the Font Software to a
new environment.

"Author" refers to any designer, engineer, programmer, technical
writer or other person who contributed to the Font Software.

PERMISSION & CONDITIONS
Permission is hereby granted, free of charge, to any person obtaining
a copy of the Font Software, to use, study, copy, merge, embed, modify,
redistribute, and sell modified and unmodified copies of the Font
Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components,
in Original or Modified Versions, may be sold by itself.

2) Original or Modified Versions of the Font Software may be bundled,
redistributed and/or sold with any software, provided that each copy
contains the above copyright notice and this license. These can be
included either as stand-alone text files, human-readable headers or
in the appropriate machine-readable metadata fields within text or
binary files as long as those fields can be easily viewed by the user.

3) No Modified Version of the Font Software may use the Reserved Font
Name(s) unless explicit written permission is granted by the corresponding
Copyright Holder. This restriction only applies to the primary font name as
distributed by the Copyright Holder.

4) The name(s) of the Copyright Holder(s) or the Author(s) of the Font
Software shall not be used to endorse or promote products derived from
this software without specific prior written permission.

5) The Font Software, modified or unmodified, in part or in whole,
must be distributed entirely under this license, and must not be
distributed under any other license. The requirement for fonts to
remain under this license does not apply to any document created
using the Font Software.

TERMINATION
This license becomes null and void if any of the above conditions are
not met.

DISCLAIMER
THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO ANY WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT
OF COPYRIGHT, PATENT, TRADE MARK, OR OTHER RIGHTS. IN NO EVENT SHALL THE
COPYRIGHT HOLDER BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
INCLUDING ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
CONSEQUENTIAL DAMAGES, WHETHER IN AN ACTION OF CONTRACT, TORT OR
OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE
USE OR OTHER DEALINGS IN THE FONT SOFTWARE.
```
