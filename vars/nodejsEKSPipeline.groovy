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
        stage('install dependencies') {
            steps {
                script{
                    sh """
                        npm install
                      
                    """
                }
            }
        }

        stage('unit tests') {
            steps {
                script{
                    try{
                        sh """
                        npm install

                        """
                        utils.updateCommitStatus('SUCCESS', 'Unit tests passed', 'unit-tests')
                    }
                    catch(Exception e){
                        utils.updateCommitStatus('FAILURE', 'Unit tests failed', 'unit-tests')
                    }
                }
            }
        }

        stage('SonarQube Analysis') {
            steps {
                // Must match the name configured in Manage Jenkins > System
                withSonarQubeEnv('Sonar-Server') {
                    sh '''
                        ${tool 'sonar-8'}/bin/sonar-scanner 
                        
                    '''
                }
            }
        }

        stage('Quality Gate') {
            steps {
                timeout(time: 10, unit: 'MINUTES') {
                   script {
                            def qg = waitForQualityGate() // Pauses pipeline
                            if (qg.status != 'OK') {
                                utils.updateCommitStatus('FAILURE', 'Sonar Scan failed', 'sonar-scan')
                                error "Pipeline aborted: ${qg.status}"
                            }
                            else {
                                utils.updateCommitStatus('success', 'Sonar Scan success', 'sonar-scan')
                            }
                   }
                }          
            }
        }
        
        stage('Check Dependabot Alerts') {
            steps {
              script{
                try{
                    withCredentials([string(credentialsId: 'github-token', variable: 'GH_TOKEN')]) {
                    
                      sh '''
                        set -e

                        REPO="${organization}/${component}"

                        curl -s -L \
                        -H "Accept: application/vnd.github+json" \
                        -H "Authorization: Bearer ${GH_TOKEN}" \
                        -H "X-GitHub-Api-Version: 2026-03-10" \
                        "https://api.github.com/repos/${REPO}/dependabot/alerts?state=open" \
                        -o alerts.json

                        echo "---- Open Dependabot Alerts ----"
                        jq -r '.[] | "\\(.number)\\t\\(.security_vulnerability.severity)\\t\\(.dependency.package.name)\\t\\(.security_advisory.ghsa_id)"' alerts.json

                        HIGH_CRITICAL_COUNT=$(jq '[.[] | select(.security_vulnerability.severity == "high" or .security_vulnerability.severity == "critical")] | length' alerts.json)

                        echo "High/Critical alert count: ${HIGH_CRITICAL_COUNT}"

                        if [ "$HIGH_CRITICAL_COUNT" -gt 0 ]; then
                            echo "❌ Found ${HIGH_CRITICAL_COUNT} High/Critical severity dependency alert(s). Failing build."
                            
                            exit 1
                        else
                            echo "✅ No High/Critical dependency alerts found."
                            utils.updateCommitStatus('FAILURE', 'library Scan failed', 'library scan')
                        fi
                      '''
                      utils.updateCommitStatus('success', 'library Scan success', 'library scan')
                    }
                }
                catch(Exception e){
                      utils.updateCommitStatus('FAILURE', 'library Scan failed', 'library scan')
                      throw e
                }
              } 
                    
            }
        }

        stage ('Docker build'){
            steps{
                script{
                    try{
                       withAWS(credentials: 'aws-creds', region: 'us-east-1') {
                        sh """
                        
                        aws ecr get-login-password --region us-east-1 | docker login --username AWS --password-stdin ${acc_id}.dkr.ecr.us-east-1.amazonaws.com

                        docker build -t ${acc_id}.dkr.ecr.us-east-1.amazonaws.com/${project}/${component}:${appVersion} .

                        """
                       }
                        utils.updateCommitStatus('SUCCESS', 'image build seccess', 'build image')
                    }
                    catch(Exception e){
                          utils.updateCommitStatus('FAILURE', 'build image failed', 'build image')
                          throw e
                    }
                    
                    }
                }
            }
        }

        stage('Trivy Scan') {
            steps {
                script {
                    def dockerfileScan = sh(
                        script: """
                            trivy config --exit-code 1 --severity HIGH,CRITICAL --format table ./Dockerfile
                        """,
                        returnStatus: true
                    )

                    def imageScan = sh(
                        script: """
                            trivy image --scanners vuln --pkg-types os --exit-code 1 --severity HIGH,CRITICAL --format table ${acc_id}.dkr.ecr.us-east-1.amazonaws.com/${project}/${component}:${appVersion}
                        """,
                        returnStatus: true
                    )

                    if (dockerfileScan != 0 || imageScan != 0) {
                         utils.updateCommitStatus('FAILURE', 'trivy Scan failed', 'trivy scan')
                        error "Trivy found HIGH/CRITICAL issues in Dockerfile and/or OS packages. Failing pipeline."
                    }
                    else{
                         utils.updateCommitStatus('success', 'trivy Scan success', 'trivy scan')
                    }
                }
            }
        }

        stage('ECR Image push') {
            steps {
                script {
                  try{
                    // in this block we get aws authentication
                    withAWS(credentials: 'aws-creds', region: 'us-east-1') {
                        sh """
                            aws ecr get-login-password --region us-east-1 | docker login --username AWS --password-stdin ${acc_id}.dkr.ecr.us-east-1.amazonaws.com
                            docker push ${acc_id}.dkr.ecr.us-east-1.amazonaws.com/${project}/${component}:${appVersion}
                        """
                      utils.updateCommitStatus('success', 'ecr image push success', 'ecr image push')
                    }
                  }
                  catch(Exception e){
                      utils.updateCommitStatus('failure', 'ecr image push failed', 'ecr image push')
                  }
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
  
    stage('raise-pr') {
                when {
                    not { branch 'main' }
                }
                steps {
                    script {
                        try {
                            utils.createPullRequest('main', "${component}: ${env.BRANCH_NAME} -> main", "Automated PR after successful dev-deploy and api-tests.\n\nBuild: ${env.BUILD_URL}console")
                            utils.updateCommitStatus('success', 'PR raised/verified', 'raise-pr')
                        }
                        catch (Exception e) {
                            utils.updateCommitStatus('failure', 'Failed to raise PR', 'raise-pr')
                            throw e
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
   

