def call(map configmap){
    // pre build section
pipeline {
    agent {
        node {
            label 'ROBOSHOP'
        }
    }
    environment {
        def appVersion = ""
        acc_id = "058713399304"
        project = configmap.get("project")
        component = configmap.get("component")
        organization = "kumarsundar04167-git"
    }

    options {
        disableConcurrentBuilds()
        timeout(time: 15, unit: 'MINUTES')
    }
    
   

    //  build section
    stages {
        stage ('read version') {
            steps {
                script {
                    def packageJson = readJSON file: 'package.json'
                    appVersion = packageJson.version
                    echo "the application version is : ${appVersion}"
                    'printenv | sort'
                }
            }
        }


        
        stage('Dev-Deploy') {
            steps {
                script{
                    try{
                      withAWS(credentials: 'aws-creds', region: 'us-east-1') {
                        sh """
                          aws eks update-kubeconfig  --region us-east-1 -name roboshop

                          cd helm

                          helm upgrade --install ${component}  \
                                        -f values-dev.yaml \
                                        --set deployment.imageVersion=${appVersion} \
                                        --wait --timeout 5m

                          kubectl rollout status deployment/${component} -n roboshop-dev --timeout=120s
                        """
                        utils.updateCommitStatus('success', 'dev deploy success', 'dev deploy')
                      }
                    }  
                    catch(Exception e){
                        utils.updateCommitStatus('failure', 'dev deploy failed', 'dev deploy')
                        throw e
                    }
                     
                }
            }
        }

    
    stage('api-test') {
      steps {
        try{
           build(
             job: '/*ROBOSHOP/catalogue-api-test',
             parameters: [
                string(name: 'NAMESPACE', value: 'roboshop-dev'),
                string(name: 'COMMIT_ID', value: "${env.GIT_COMMIT}")
             ],
             wait: true,
             propagate: true
           )
           utils.updateCommitStatus('success', 'api test success', 'api test')
        }
        catch(Exception e){
            utils.updateCommitStatus('failure', 'api test failed', 'api test')
            throw e 
        }
      }
    }
  
    stage('promote image'){
       steps{
          script{
             withAWS(credentials: 'aws-creds', region: 'us-east-1') {
             sh """
               docker pull ${acc_id}.dkr.ecr.us-east-1.amazonaws.com/${project}/${component}:${appVersion}
               docker tag ${acc_id}.dkr.ecr.us-east-1.amazonaws.com/${project}/${component}:${appVersion} ${acc_id}.dkr.ecr.us-east-1.amazonaws.com/${project}/${component}:${env.GIT_COMMIT}
               docker push ${acc_id}.dkr.ecr.us-east-1.amazonaws.com/${project}/${component}:${env.GIT_COMMIT}
             """
             }
          }
       }
    }
    

    }
    // post build section, here configuration of slack or email takes place
    post {
        always {
            echo "Pipeline execution completed"
        }
        success {
           slackSend(
                    channel: '#jenkins-alerts-90s',
                    color: "good",
                    message: "*success: Job `${env.JOB_NAME}` (#${env.BUILD_NUMBER})\n<${env.BUILD_URL}|View Build Logs>"
                )
        }
        failure {
           slackSend(
                    channel: '#jenkins-alerts-90s',
                    color: "good",
                    message: "failed: Job `${env.JOB_NAME}` (#${env.BUILD_NUMBER})\n<${env.BUILD_URL}|View Build Logs>"
                )
        }
    }
}
   

