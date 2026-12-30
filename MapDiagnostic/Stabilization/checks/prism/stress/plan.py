from pathlib import Path
import sys
def stress():
 a=['s0-idle idle 2300','s0-menu gc 3000','s0-start refs 800','s1-load launch 3000','s1-arrive move 12500 -120.5 214 -216.5 113','s1-gt open 8500 1','s1-start check 900','s1-before shot 650','s1-shut close 1500','s1-pre_gc gc 2700','s1-pre_refs refs 500']
 for i in [1,2,3]:
  k='s'+str(i)+'-'
  a.extend(k+s for s in ['cycles cycle 0 100','idle idle 2100','cycle_gc gc 3000','cycle_refs refs 650','open open 4000 1','reload reload 3300','rebuild open 6000 1','depth check 900','orbit orbit 7000 1','slice cut 6200 1','level pose 4300 48 32 114 4.5','cutshot shot 650','hide close 1350','save save 750','flat export 750 2d 1','abort cancel 950 3d 1 270','finish export 900 3d 5','clean gc 3000','after refs 600'])
 a+=['s4-west flight 15500 -392.5 -152.5 151','s4-west_hold idle 4500','s4-west3d open 6000 1','s4-westcheck check 900','s4-shot shot 850','s4-ae flight 26000 -360.5 280.5 179','s4-ae_hold idle 10000','s4-ae3d open 11000 1','s4-aecheck check 900','s4-aeshot shot 850','s4-orbit orbit 11000 1','s4-cut cut 9500 1','s4-inside pose 5000 42 34 186 5.5','s4-aecut shot 850','s4-aeagain open 8200 1','s4-aerecheck check 1400','s4-aeverify check 1950','s4-aelast check 1150','s4-aecapture shot 700','s4-aeclose close 2500','s4-aegc gc 3100','s4-aerefs refs 600','s4-aenogui1 idle 11000','s4-aenogui2 idle 11000','s4-aenogui3 idle 11000','s4-east flight 21000 -40.5 264.5 165','s4-east_hide idle 4000','s4-east3d open 7500 1','s4-eastcheck check 950','s4-eastshot shot 950','s4-home flight 26000 -120.5 -216.5 113','s4-stay idle 10500','s4-final open 9500 1','s4-clear check 900','s4-off close 2200','s4-save save 850']
 for i in [1,2,3]:
  k='d'+str(i)+'-'
  a.extend(k+s for s in ['nether dim 4700 -1','nether-map open 4500 0','nether-close close 1100','world dim 3700 0','return move 9600 -120.5 214 -216.5 113','base open 7300 1','check check 900','shut close 1300','clean gc 3000','live refs 700'])
 a+=['s5-leave leave 5000','s5-post gc 3500','s5-again gc 3500','s5-refs refs 1000','s5-histo idle 9500','s5-refs2 refs 850']
 for i in [1,2]:
  k='r'+str(i)+'-'
  a.extend(k+s for s in ['again launch 3500','move move 10000 -120.5 214 -216.5 113','view open 8500 1','check check 950','off close 1150','exit leave 4100','post gc 2700','again_gc gc 3200','live refs 1200'])
 a+=['last-histo idle 12500','last-refs refs 1100','end quit 0']
 for i in [2,3]:
  a=[line.replace(f'd{i}-nether dim 4700 -1',f'd{i}-nether dim 500 -1').replace(f'd{i}-nether-map open 4500 0',f'd{i}-nether-map open 3300 0').replace(f'd{i}-nether-close close 1100',f'd{i}-nether-close close 500') for line in a]
 i=a.index('d3-nether-map open 3300 0')
 a[i:i+1]=['d3-nether-map open 1550 0','d3-second open 2550 0']
 return a
if __name__=='__main__':
 lines=stress()
 f=Path('observer/run-'+sys.argv[1]+'-stress')
 f.mkdir(exist_ok=True)
 (f/'plan.txt').write_text('\n'.join(lines)+'\n')
 print(len(lines),'steps',sum(int(i.split()[2]) for i in lines)*.001,'s plus cycles/exports')
