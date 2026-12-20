using System;
using System.IO;
using System.Reflection;
using System.Windows.Forms;

[assembly: AssemblyVersion("6.23.3.0")]
[assembly: AssemblyInformationalVersion("6.23.3")]
[assembly: AssemblyProduct("MAA")]

class Fixture
{
    [STAThread]
    static void Main(string[] args)
    {
        File.AppendAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "starts.txt"),
            "started " + String.Join(" ", args) + Environment.NewLine);
        Application.Run(new Form { Text = "MAA path test", ShowInTaskbar = true, Opacity = 0.01,
            StartPosition = FormStartPosition.Manual, Left = -30000, Top = -30000, Width = 100, Height = 100 });
    }
}
