#!/usr/bin/env python3
"""Uso: bk_patch_qbank.py <dir_extraido>
Mueve las question_bank_entry de la categoria 'top' (id 3) a una categoria hija 'Default' (id 99): el seed del laboratorio (mkq.php)
puso preguntas directamente bajo 'top', lo que hace fallar el restore (questioncategoryid NULL)."""
import re,sys
d=sys.argv[1]
q=open(d+'/questions.xml',encoding='utf-8').read()
i=q.index('<question_bank_entries>'); j=q.index('</question_bank_entries>')+len('</question_bank_entries>')
entries=q[i:j].replace('<questioncategoryid>3</questioncategoryid>','<questioncategoryid>99</questioncategoryid>')
top=q[:i]+'<question_bank_entries>\n    </question_bank_entries>'+q[j:]
child='''  <question_category id="99">
    <name>Default for Cuestionario Demo</name>
    <contextid>31</contextid>
    <contextlevel>70</contextlevel>
    <contextinstanceid>6</contextinstanceid>
    <info></info>
    <infoformat>0</infoformat>
    <stamp>unknownhost+261006154741+PATCHED</stamp>
    <parent>3</parent>
    <sortorder>999</sortorder>
    <idnumber>$@NULL@$</idnumber>
    '''+entries+'''
  </question_category>
'''
top=top.replace('</question_categories>',child+'</question_categories>')
open(d+'/questions.xml','w',encoding='utf-8').write(top)
p=d+'/activities/quiz_6/inforef.xml'
s=open(p).read().replace('<id>3</id>\n    </question_category>','<id>3</id>\n    </question_category>\n    <question_category>\n      <id>99</id>\n    </question_category>')
open(p,'w').write(s)
