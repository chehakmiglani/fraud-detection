output "url" {
  value = "https://${local.site}"
}
output "update_command" {
  value = "az vm run-command invoke -g ${azurerm_resource_group.main.name} -n server --command-id RunShellScript --scripts \"bash /opt/fraud-detection/deploy/server.sh ${var.repo_url} ${var.git_ref} ${local.site}\""
}
output "stop_paying_for_the_server" {
  value = "az vm deallocate -g ${azurerm_resource_group.main.name} -n server"
}
