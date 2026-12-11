import unittest
from analyze_online_resources import delta,process_delta,process_ticks,cpu,missing
class Counters(unittest.TestCase):
 def test_reset_is_unknown(self):
  self.assertIsNone(delta(10,2));self.assertIsNone(delta(None,2));self.assertEqual(delta(10,12),2)
 def test_missing_process_is_unknown(self):self.assertIsNone(process_ticks('UNAVAILABLE:AccessDeniedException'))
 def test_pid_restart_is_not_cpu_usage(self):
  def stat(start,ticks):
   x=['0']*20;x[11]=str(ticks);x[19]=str(start);return '12 (postgres worker) '+' '.join(x)
  self.assertIsNone(process_delta(stat(1,10),stat(2,100)));self.assertEqual(process_delta(stat(1,10),stat(1,13)),3)
 def test_nested_missing_counter(self):self.assertEqual(missing({'processes':{'12':{'io':'UNAVAILABLE:Denied'}}})['/processes/*/io'],1)
 def test_per_core_counters(self):self.assertEqual(cpu('cpu0 1 2 3 4 5 6 7 8\n')['cpu0'],[1,2,3,4,5,6,7,8])
if __name__=='__main__':unittest.main()
