from pathlib import Path
from docx import Document
out=Path('output/lab4_new_formula')
d=Document(out/'Лабораторная_работа_4_Олешко_БПС2603_диагональ_f.docx')
t=d.tables[2]
for idx in [21,4,3,2,1]:
 tr=t.rows[idx]._tr;t._tbl.remove(tr)
for p in d.paragraphs:
 if p.text.startswith('В столбцах указаны i ='):
  p.runs[0].text='В столбцах указаны номера наборов i = 0…15, в строках — Y₀…Y₁₅. Значения f(i) стоят на главной диагонали: 1111111011111111. Вне диагонали — нули. Таблица показывает вклад каждого Yᵢ в функцию f.'
  for r in p.runs[1:]:r.text=''
assert len(t.rows)==17 and len(t.columns)==17
assert [t.cell(j+1,j+1).text for j in range(16)]==list('1111111011111111')
d.save(out/'Лабораторная_работа_4_Олешко_БПС2603_таблица_f.docx')
