 def call(map configmap) {
  pipeline {
     agent any
      environment{
        project = configmap.get("project")
        component = configmap.get("component")
      }
      stages {
        stage('Build') {
            steps {
                script {
                  sh """  
                     echo "Building the application"
                     echo "project is ${project}, component is ${component}"
                  """
                }
            }
        }
        stage('Test') {
            steps {
                echo "Running tests"
                // Add test commands here
            }
        }
        stage('Deploy') {
            steps {
                echo "Deploying application"
                // Add deployment commands here
            }
        }
     }
   
  }

}