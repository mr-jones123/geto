// CopperPan Bistro - Simple client-side JS
document.addEventListener('DOMContentLoaded', function() {
  // Private dining inquiry form submission (no user data stored)
  document.querySelector('#private-dining form').addEventListener('submit', function(e) {
    e.preventDefault();
    alert('Inquiry submitted. Please contact us at the email on file.');
  });

  // Newsletter sign-up
  document.querySelector('#newsletter form').addEventListener('submit', function(e) {
    e.preventDefault();
    alert('Newsletter sign-up submitted.');
  });
});
