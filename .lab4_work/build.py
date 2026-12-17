from pathlib import Path
import xml.etree.ElementTree as E
import zipfile
out=Path('output/lab4_new_formula');src=Path('/home/m/Downloads/Telegram Desktop/output')
for x in ['tests','logs']: (out/x).mkdir(parents=True,exist_ok=True)
root=E.parse(src/'Decoder_4_v12.circ').getroot();root.remove(root.find("circuit[@name='Task3']"));root.find('main').set('name','Task3')
c=E.SubElement(root,'circuit',name='Task3')
def comp(name,x,y,lib='0',**attrs):
 attrs.setdefault('labelfont','SansSerif plain 12');e=E.SubElement(c,'comp',{'lib':lib,'loc':f'({x},{y})','name':name})
 for k,v in attrs.items():E.SubElement(e,'a',name=k,val=str(v))
 return e
def wire(x,y,X,Y):
 if (x,y)!=(X,Y):E.SubElement(c,'wire',{'from':f'({x},{y})','to':f'({X},{Y})'})
def tun(label,x,y,facing):comp('Tunnel',x,y,label=label,facing=facing)
def output(label,x,y):
 wire(x,y,x+40,y);comp('Pin',x+40,y,label=label,type='output',facing='west',labelloc='east',appearance='classic')
def gate(name,x,y,ins,label,pin=False):
 n=len(ins);comp(name+' Gate',x,y,'1',**({'inputs':n,'size':50} if n>1 else {}))
 offsets={1:[0],2:[-20,20],3:[-20,0,20],4:[-20,-10,10,20],5:[-20,-10,0,10,20]}[n]
 for k,(lab,dy) in enumerate(zip(ins,offsets)):
  sy=y+([-60,-20,20,60][k] if n==4 else [-60,-30,0,30,60][k] if n==5 else dy)
  mid=x-(70 if k in [0,n-1] else 80)
  tun(lab,x-130,sy,'east');wire(x-130,sy,mid,sy);wire(mid,sy,mid,y+dy);wire(mid,y+dy,x-(30 if n==1 else 60 if name=='NAND' else 50),y+dy)
 wire(x,y,x+20,y);wire(x+20,y,x+20,y+40);tun(label,x+20,y+40,'west')
 if pin:output(label,x+20,y)
for j,v in enumerate('abcd'):
 x=90+340*j;comp('Pin',x,60,label=v,appearance='classic');wire(x,60,x+40,60);tun(v,x+40,60,'west');gate('NOT',x+230,60,[v],'n'+v)
for i in range(16):
 x=260+(i%4)*340;y=220+(i//4)*170
 gate('AND',x,y,[('n' if b=='0' else '')+v for b,v in zip(f'{i:04b}','abcd')],'Y'+str(i),True)
gate('OR',260,940,['Y0','Y1','Y2','Y3','Y4'],'g0')
gate('OR',600,940,['Y5','Y6','Y8','Y9','Y10'],'g1')
gate('OR',940,940,['Y11','Y12','Y13','Y14','Y15'],'g2')
gate('OR',1280,940,['g0','g1','g2'],'F',True)
gate('OR',260,1120,['a','nb','nc','nd'],'Fmin',True)
# Direct expression b*((not(a*c))*(not d)+a)+not(b*c)
gate('NAND',260,1320,['a','c'],'nac')
gate('AND',600,1320,['nac','nd'],'t')
gate('OR',940,1320,['t','a'],'s')
gate('AND',1280,1320,['b','s'],'bs')
gate('NAND',600,1470,['b','c'],'nbc')
gate('OR',1280,1470,['bs','nbc'],'Fsrc',True)
E.indent(root);E.ElementTree(root).write(out/'Decoder_4_v12.circ',encoding='utf-8',xml_declaration=True)
with zipfile.ZipFile(src/'Logisim_лабораторная_4_вариант_12.zip') as z:
 for task in ['Task1','Task2']:(out/'tests'/f'{task}.txt').write_bytes(z.read(f'tests/{task}.txt'))
rows=[]
for i in range(16):
 a,b,cc,d=map(int,f'{i:04b}');f=int(b and ((not(a and cc)) and not d or a) or not(b and cc));assert f==int(a or not b or not cc or not d)
 rows.append(' '.join(map(str,[a,b,cc,d]+[int(i==j) for j in range(16)]+[f]*3)))
(out/'tests/Task3.txt').write_text('a b c d '+' '.join('Y'+str(i) for i in range(16))+' F Fmin Fsrc\n'+'\n'.join(rows)+'\n')
print('f =',''.join(row.split()[-1] for row in rows))
