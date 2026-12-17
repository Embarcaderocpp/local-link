from pathlib import Path
from docx import Document
from docx.shared import Cm,Pt,RGBColor
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from PIL import Image,ImageChops
out=Path('output/lab4_new_formula');tmp=Path('.lab4_work')
d=Document('/home/m/Downloads/Telegram Desktop/output/Лабораторная_работа_4_Олешко_БПС2603.docx')
body=d.element.body
for e in list(body)[42:]:
 if e.tag!=qn('w:sectPr'):body.remove(e)
sub=str.maketrans('0123456789','₀₁₂₃₄₅₆₇₈₉')
def ys(i):return 'Y'+str(i).translate(sub)
def p(text,style=None):
 x=d.add_paragraph(text,style);x.paragraph_format.first_line_indent=Cm(0)
 if x._p.getprevious() is not None and x._p.getprevious().tag==qn('w:tbl'):x.paragraph_format.space_before=Pt(6)
 return x
def h(text,new=False):
 x=p(text,'Heading 1');x.paragraph_format.page_break_before=new;return x
def eq(text):
 x=p('');x.alignment=1;x.paragraph_format.space_after=Pt(4)
 m=OxmlElement('m:oMath');r=OxmlElement('m:r');t=OxmlElement('m:t');t.text=text;r.append(t);m.append(r);x._p.append(m)
 return x
def table(headers,rows,widths=None,size=10):
 t=d.add_table(rows=1,cols=len(headers));t.autofit=False
 for ri,(row,vals) in enumerate(zip([t.rows[0]]+[t.add_row() for _ in rows],[headers]+rows)):
  trpr=row._tr.get_or_add_trPr();trpr.append(OxmlElement('w:cantSplit'))
  for ci,(cell,v) in enumerate(zip(row.cells,vals)):
   cell.text=str(v);cell.vertical_alignment=1
   tcpr=cell._tc.get_or_add_tcPr();b=OxmlElement('w:tcBorders')
   for edge in ['top','left','bottom','right']:
    e=OxmlElement('w:'+edge);e.set(qn('w:val'),'single');e.set(qn('w:sz'),'4');e.set(qn('w:color'),'BFBFBF');b.append(e)
   tcpr.append(b)
   margins=OxmlElement('w:tcMar')
   for edge in ['top','bottom','left','right']:
    e=OxmlElement('w:'+edge);e.set(qn('w:w'),'20');e.set(qn('w:type'),'dxa');margins.append(e)
   tcpr.append(margins)
   if ri==0 or ci==0 or (len(headers)==17 and ri==len(rows)):
    sh=OxmlElement('w:shd');sh.set(qn('w:fill'),'EAEAEA');tcpr.append(sh)
   elif len(headers)==17 and 5<=ri<=20 and ri-5==ci-1:
    sh=OxmlElement('w:shd');sh.set(qn('w:fill'),'E7EDF2');tcpr.append(sh)
   for pp in cell.paragraphs:
    pp.alignment=1;pp.paragraph_format.first_line_indent=Cm(0);pp.paragraph_format.space_after=Pt(2);pp.paragraph_format.space_before=Pt(2);pp.paragraph_format.line_spacing=1
    for r in pp.runs:r.font.size=Pt(size);r.bold=ri==0 or ci==0
 for i,col in enumerate(t.columns):
  col.width=Cm(widths[i] if widths else 16.5/len(headers))
  for cell in col.cells:cell.width=col.width
 t.rows[0]._tr.get_or_add_trPr().append(OxmlElement('w:tblHeader'))
 return t
im=Image.open(tmp/'task3.png')
def trim(im,pad=20):
 bb=ImageChops.difference(im,Image.new('RGB',im.size,'white')).getbbox()
 return im.crop((max(0,bb[0]-pad),max(0,bb[1]-pad),min(im.width,bb[2]+pad),min(im.height,bb[3]+pad)))
def tile(boxes,name,cols=2):
 ims=[trim(im.crop(tuple(int(v*2) for v in box))) for box in boxes]
 w=max(x.width for x in ims)+50;hh=max(x.height for x in ims)+25
 result=Image.new('RGB',(cols*w,((len(ims)+cols-1)//cols)*hh),'white')
 for i,x in enumerate(ims):result.paste(x,((i%cols)*w,(i//cols)*hh))
 trim(result).save(tmp/name)
def pic(name,width=16.5):
 x=p('');x.alignment=1;x.paragraph_format.space_after=Pt(3);x.paragraph_format.keep_with_next=True;x.add_run().add_picture(str(tmp/name),width=Cm(width))
def cap(text):
 x=p(text);x.alignment=1
 for r in x.runs:r.font.size=Pt(10)
for group,start in [('dec0',0),('dec8',8)]:
 boxes=[]
 for i in range(start,start+8):
  x=260+(i%4)*340;y=220+(i//4)*170;boxes.append((x-180,y-80,x+110,y+80))
 tile(boxes,group+'.png')
tile([(j*340+45,25,j*340+375,120) for j in range(4)],'inputs.png')
tile([(x-185,850,x+110,1020) for x in [260,600,940,1280]],'function.png')
tile([(70,1030,390,1200)],'minimal.png',1)
tile([(x-185,y-65,x+110,y+70) for x,y in [(260,1320),(600,1320),(940,1320),(1280,1320),(600,1470),(1280,1470)]],'source.png')
# Page 5
h('Задание 3  Расчёт функции и диагональная таблица',True)
p('Функция варианта 12 содержит четыре переменные. Обозначим a = x₁, b = x₂, c = x₃, d = x₄. Номер входного набора i = 8a + 4b + 2c + d; a — старший разряд.')
eq('f = x₂·[¬(x₁·x₃)·¬x₄ ∨ x₁] ∨ ¬(x₂·x₃)')
eq('f = b·[¬(a·c)·¬d ∨ a] ∨ ¬(b·c)')
p('По законам де Моргана и поглощения:')
eq('¬(a·c)·¬d ∨ a = (¬a ∨ ¬c)·¬d ∨ a = a ∨ ¬d')
eq('f = b·(a ∨ ¬d) ∨ ¬b ∨ ¬c = a ∨ ¬b ∨ ¬c ∨ ¬d')
p('Столбцы таблицы соответствуют i = 0…15, строки Y₀…Y₁₅ — выходам дешифратора. Единицы выходов расположены на главной диагонали.')
rows=[]
for j,v in enumerate(['a','b','c','d']):rows.append([v]+[(i>>(3-j))&1 for i in range(16)])
for j in range(16):rows.append([ys(j)]+[int(i==j) for i in range(16)])
rows.append(['f']+[int(i!=7) for i in range(16)])
table(['i']+list(range(16)),rows,[1.3]+[0.95]*16,size=9)
p('Функция равна нулю только при abcd = 0111 (i = 7). На остальных 15 наборах f = 1. Последовательность f: 1111111011111111.')
# Page 6
h('Задание 3  Система уравнений и выходы Y₀–Y₇',True)
p('Каждый Yᵢ — конъюнкция четырёх переменных: нулевому разряду номера i соответствует отрицание, единичному — прямая переменная.')
for i in range(8):
 terms=[]
 for j in [i,i+8]:terms.append(ys(j)+' = '+'·'.join(('¬' if b=='0' else '')+v for b,v in zip(f'{j:04b}','abcd')))
 eq('     '.join(terms))
p('В подсхеме Task3 одноимённые туннели соединены; префикс n обозначает отрицание. При a = 0 активен один из выходов Y₀…Y₇.')
pic('dec0.png',12.0);cap('Рисунок 3 — Выходы Y₀…Y₇ дешифратора 4→16 в Logisim')
# Page 7
h('Задание 3  Входы и выходы Y₈–Y₁₅',True)
p('Входные контакты a, b, c, d имеют разрядность 1. Четыре инвертора формируют сигналы na, nb, nc, nd.')
pic('inputs.png',15);cap('Рисунок 4 — Входы и формирование инверсных сигналов')
p('При a = 1 активен один из выходов Y₈…Y₁₅, а выходы Y₀…Y₇ равны нулю.')
pic('dec8.png',12.0);cap('Рисунок 5 — Выходы Y₈…Y₁₅ дешифратора 4→16 в Logisim')
# Page 8
h('Задание 3  Формирование функции',True)
p('К суммирующим элементам ИЛИ подключены все выходы, кроме Y₇. Для удобства соединения разбиты на три группы:')
eq('g0 = Y₀ ∨ Y₁ ∨ Y₂ ∨ Y₃ ∨ Y₄')
eq('g1 = Y₅ ∨ Y₆ ∨ Y₈ ∨ Y₉ ∨ Y₁₀')
eq('g2 = Y₁₁ ∨ Y₁₂ ∨ Y₁₃ ∨ Y₁₄ ∨ Y₁₅')
eq('F = g0 ∨ g1 ∨ g2 = ¬Y₇')
pic('function.png',14);cap('Рисунок 6 — Объединение выходов дешифратора в F')
p('Контрольный выход Fmin реализует упрощённую функцию a ∨ ¬b ∨ ¬c ∨ ¬d.')
pic('minimal.png',5.5);cap('Рисунок 7 — Реализация упрощённой функции Fmin')
p('Например, при abcd = 0111 активен Y₇, который не включён в сумму: F = 0. При abcd = 0110 активен Y₆, поэтому F = 1. Полный дешифратор всегда включает ровно один Yᵢ, в том числе при f = 0.')
# Page 9
h('Проверка исходной формулы в Logisim',True)
p('Выход Fsrc вычисляет исходную формулу напрямую. Промежуточные сигналы: nac = ¬(a·c), t = nac·¬d, s = t ∨ a, bs = b·s, nbc = ¬(b·c). Итог: Fsrc = bs ∨ nbc.')
pic('source.png',15);cap('Рисунок 8 — Прямая реализация исходной формулы с выходом Fsrc')
p('Проверка схем','Heading 2')
p('В Logisim-evolution 5.0.0 выполнен полный перебор входных наборов средством Test Vector. Для Task3 проверены все 16 выходов Yᵢ и совпадение F, Fmin, Fsrc с рассчитанным f.')
table(['Подсхема','Наборы','Пройдено','Ошибок'],[['Task1','000…111',8,0],['Task2','000…111',8,0],['Task3','0000…1111',16,0],['Всего','Полный перебор',32,0]],size=11)
p('Порядок повторения проверки','Heading 2')
p('Открыть Decoder_4_v12.circ, выбрать Task1, Task2 или Task3. В окне Test Vector загрузить одноимённый файл из папки tests. Для Task3 ожидается Passed: 16, Failed: 0. Журналы запусков сохранены в папке logs.')
p('Вывод','Heading 2')
p('Построены три схемы дешифраторов. Все 32 тестовых набора пройдены без ошибок. В задании 3 функция f = a ∨ ¬b ∨ ¬c ∨ ¬d реализована через дешифратор 4→16 и объединение всех выходов, кроме Y₇. Исходная формула, упрощённая форма и реализация через дешифратор совпадают на всех 16 наборах.')
d.save(out/'Лабораторная_работа_4_Олешко_БПС2603_обновлено.docx')
print(out)
