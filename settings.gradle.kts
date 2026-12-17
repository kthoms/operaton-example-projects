rootProject.name = "operaton-example-projects-aggregate"

include("examples:operaton-flowset-sso")
project(":examples:operaton-flowset-sso").projectDir = file("examples/operaton-flowset-sso")

include("examples:liability-claims-openshift:engine-plugin")
project(":examples:liability-claims-openshift:engine-plugin").projectDir = file("examples/liability-claims-openshift/engine-plugin")

include("examples:liability-claims-openshift:process-application")
project(":examples:liability-claims-openshift:process-application").projectDir = file("examples/liability-claims-openshift/process-application")

include("examples:liability-claims-openshift:engine")
project(":examples:liability-claims-openshift:engine").projectDir = file("examples/liability-claims-openshift/engine")

include("examples:liability-claims-openshift:portal")
project(":examples:liability-claims-openshift:portal").projectDir = file("examples/liability-claims-openshift/portal")

include("examples:liability-claims-openshift:worker-java")
project(":examples:liability-claims-openshift:worker-java").projectDir = file("examples/liability-claims-openshift/worker-java")

include("examples:liability-claims-openshift:integration-tests")
project(":examples:liability-claims-openshift:integration-tests").projectDir = file("examples/liability-claims-openshift/integration-tests")
