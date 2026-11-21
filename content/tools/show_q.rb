require 'yaml'
ARGV.each do |id|
  if id.start_with?('qz-')
    Dir['quizzes/*.yml'].each { |f| (YAML.load_file(f)['quizzes']||[]).each { |q| puts "#{id}: #{q['question'].strip}" if q['id']==id } }
  else
    n = id[2,2]; y = YAML.load_file("exams/exam-#{n}.yml")
    q = y['questions'].find { |x| x['id']==id }; puts "#{id}: #{q['question']}"
  end
end
