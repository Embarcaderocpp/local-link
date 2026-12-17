from pathlib import Path
from docx import Document
out=Path('output/lab4_new_formula')
d=Document(out/'Лабораторная_работа_4_Олешко_БПС2603_обновлено.docx')
t=d.tables[2]
for j in range(16):
 for i in range(16):
  cell=t.cell(j+5,i+1)
  cell.paragraphs[0].runs[0].text=str(int(i==j and i!=7))
for p in d.paragraphs:
 if p.text.startswith('Столбцы таблицы соответствуют'):
  p.runs[0].text='В столбцах указаны i = 0…15, в строках — Y₀…Y₁₅. На диагонали записаны значения f(i), вне диагонали — нули. Ячейки показывают вклад каждого Yᵢ в функцию f.'
  for r in p.runs[1:]:r.text=''
d.save(out/'Лабораторная_работа_4_Олешко_БПС2603_диагональ_f.docx')
print(out/'Лабораторная_работа_4_Олешко_БПС2603_диагональ_f.docx')
