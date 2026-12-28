# The pinned 2.0.4 generator only understands field-local mappings.
# Expand MetaGame's two factory declarations in build/, never in the source XML.
param([string]$Generator, [Parameter(ValueFromRemainingArguments)] [string[]]$Solutions)
$ErrorActionPreference = 'Stop'
$dir = Join-Path (Split-Path $Generator) 'xml'
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$model = New-Object System.Xml.XmlDocument
$model.PreserveWhitespace = $true
$model.Load((Join-Path $PSScriptRoot 'solution.xml'))
foreach ($definition in $model.SelectNodes('//dynamic')) {
    $module = $definition.ParentNode
    $name = $definition.GetAttribute('name')
    foreach ($field in $module.SelectNodes("bean/variable[@type='$name']")) {
        $field.SetAttribute('type', 'dynamic')
        $field.InnerXml = $definition.InnerXml
    }
    $null = $module.RemoveChild($definition)
}
$model.Save((Join-Path $dir 'solution.xml'))
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'solution.linkd.xml'), (Join-Path $PSScriptRoot 'solution.server.xml') -Destination $dir
foreach ($file in $Solutions) {
    if ($file -eq 'world.xml') {
        $world = Join-Path $dir 'WorldDemo'
        New-Item -ItemType Directory -Force -Path $world | Out-Null
        Copy-Item -LiteralPath $file -Destination $world
        $file = 'WorldDemo/world.xml'
    }
    $inputFile = Join-Path $dir $file
    if (!(Test-Path -LiteralPath $inputFile)) { $inputFile = $file }
    & $Generator $inputFile
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
}
